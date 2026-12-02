# 主代理代码抽查记录

> 目的：独立复核 subagent 的关键结论，记录确认/修正，避免后续误传。
> 方式：直接读取工作树代码，未运行攻击、未修改文件。
> 行号基于 2026-11-30 工作树。

## 复核结论一览

| 结论 | 状态 | 说明 |
| --- | --- | --- |
| Ratchet 在 AEAD 前改写状态 | ✅ 确认 | 见下文 1 |
| 邀请码进程级一次性、重启置为已用 | ✅ 确认 | 见下文 2 |
| `/v1/server` 全局 128 nonce 池 | ✅ 确认 | 见下文 3 |
| Bearer token 明文存库、无吊销 | ✅ 确认 | 见下文 4 |
| Reset 不删除服务器身份 | ✅ 确认 | 见下文 5 |
| 回执/输入状态强制开启 | ✅ 确认 | 见下文 6 |
| Burn-after-reading 未实现 | ✅ 确认 | 见下文 7 |
| 资料更新后重复发放 OPK | ✅ 确认 | 见下文 8 |
| 群消息不校验发送者成员身份 | ✅ 确认 | 见下文 9 |
| Android release 允许明文 + TOFU | ⚠️ 部分修正 | TOFU 是文档设计；release 明文才是缺陷，见下文 10 |
| FFI 导出身份种子 | ✅ 确认 | 见下文 11 |
| 孤儿头像上传无上限 | ✅ 确认 | 见下文 12 |
| 通知只取全局最新一条 | ✅ 确认 | 见下文 13 |
| 重试生成新 envelope ID | ✅ 确认 | 见下文 14 |
| 单把锁包住网络 I/O | ✅ 确认 | 见下文 15 |
| 单 JSON blob、无迁移 | ✅ 确认 | 见下文 16 |
| GUI 崩溃不自动重启 | ✅ 确认 | 见下文 17 |
| 服务器无优雅关闭 | ✅ 确认 | 见下文 18 |

---

## 1. Ratchet 非事务化（S-1 / R1）

`core/src/session.rs:268-317`：`decrypt()` 先根据新 `ratchet.dh_public` 改写 `root_key`、`recv_chain`、`recv_ratchet_pub`、`recv_n`、`send_chain`，并在跳过窗口里 `self.skipped.remove(...)`，最后才 `key.open(...)` 验证 AEAD。

```rust
if self.recv_ratchet_pub != Some(ratchet.dh_public) {
    ...
    self.root_key = root;
    self.recv_chain = Some(chain);
    self.recv_ratchet_pub = Some(ratchet.dh_public);
    self.recv_n = 0;
    self.send_chain = None;
}
...
let key = AeadKey::from_slice(&message_key)?;
key.open(&nonce, &aad, &envelope.ciphertext)
    .map_err(|_| SessionError::Authentication)
```

结论：任何能投递信封的主体（恶意服务器改库/重放，或已建立会话的恶意成员）都能让状态在认证失败前推进，后续合法消息持续失败。现有测试只断言返回错误，未断言状态仍可用（`session.rs:845-857`）。

## 2. 邀请码一次性（功能 #1）

`server/src/api.rs:159-162`：启动时若有成员则强制把 `invite_used` 置为 true。

```rust
let mut invite_used = store::invite_used(&connection)?;
if !invite_used && store::has_member(&connection)? {
    store::mark_invite_used(&connection)?;
    invite_used = true;
}
```

`server/src/api.rs:630-665`：兑换用 `compare_exchange(false, true)`，成功后 `mark_invite_used`；失败才回退。没有签发新邀请的路由。`server-gui/.../OverviewScreen.kt:329` 也明确写「invite rotation ... absent」。

结论：最多 owner + 1 member，三人以上群组无法组成。

## 3. 全局 nonce 池（S-2 / R5）

`server/src/api.rs:264-291`：`issue_nonce` 使用单个 `Mutex<VecDeque<(nonce, issued_at)>>`，`MAX_PENDING_NONCES` 满时直接 `pop_front()` 淘汰最旧 nonce。`GET /v1/server`（未认证）每次调用都会签发一个。

```rust
while nonces.len() >= MAX_PENDING_NONCES {
    nonces.pop_front();
}
nonces.push_back((nonce, now_ms));
```

结论：任意客户端刷 128 次 `/v1/server` 即可清空所有待用 nonce；已认证用户也会被挤掉。

## 4. Token 明文、无吊销（S-4）

`server/src/store.rs:520-560`：`tokens` 表直接存原始 `token` 字符串，`lookup_token` 用 `WHERE token = ?1`；没有 session generation / revoked 字段。`issue_token` 只清理过期行，不吊销旧 token。

对照 `docs/protocol.md:1094-1099`：「stored hashed ... re-authentication rotates it」。

结论：DB/备份泄露即获得 24h 全权限；重新认证不会使旧 token 失效。

## 5. Reset 不删服务器身份（功能 #2）

`android/.../SynaRepository.kt:1683-1711`：`resetAccount()` 只停轮询、关会话/身份、`store.wipe()`、删附件/头像/壁纸、重置 `PersistedState`。没有任何网络删除请求。

`server/src/api.rs` 路由表中没有 `DELETE /v1/identity`（对照 `docs/roadmap.md:56`）。

结论：owner reset 后服务器仍注册旧身份，setup 码已用，无法重新认领。

## 6. 回执/输入状态强制开启（功能 #4）

`SynaRepository.kt:1407-1426`：`markRead()` 找到所有未回执的入站消息后直接 `sendReceiptLocked`，无设置判断。

`SynaRepository.kt:1467-1495`：`sendTyping()` 只做 1.5s 节流，无开关；`ChatScreen.kt:860` 每次文本变化都触发 `onTyping`。

`Models.kt:21-27` 的 `Settings` 没有回执/输入字段。

对照 `docs/00-decisions.md:163-164,270`：「off by default；users can enable them」。

## 7. Burn-after-reading 缺失（功能 #3）

`Components.kt:82-89` 的对话框只有 Off / 1 hour / 1 day / 7 days；`SynaRepository.kt:1569-1578` 也只接受这四个值，其它值抛 `IllegalArgumentException`。

全仓没有 `burn` 消息类型或读后回执逻辑（对照 `docs/00-decisions.md:259-270` 要求 8s/30s/2m + burn receipt + 群内按成员）。

## 8. OPK 重复发放（功能 #6）

`server/src/api.rs:781-782`：任意 bundle 上传成功后无条件 `store::reset_opk_served(&db, caller)`。

`android/.../SynaRepository.kt:501-509` 的 `syncProfileLocked` 会复用 `current.prekeys.bundle`，仅调用 `id.rebuildPrekeyBundle(...)` 重绑身份文档；`ffi/src/lib.rs:998-1017` 不会换 OPK。

结论：改名字/头像后再加新联系人，可能拿到已经发给别人的 OPK；违反 `docs/protocol.md:153-157`。

## 9. 群消息发送者未校验成员身份（S-6）

`SynaRepository.kt:2733-2737`：分发顺序是 `groupId != null` 先进入 `processGroupRatchetLocked`，`blockedPeerIds` 判断在其后。

`SynaRepository.kt:3121-3129`：只校验 `group.membershipHashHex`，随后 `sessions[info.senderIdHex]` 解密；没有 `group.members.any { it.synaIdHex == info.senderIdHex }`。

`server/src/api.rs:798-807` 的 `send_envelope` 只校验 `header.sender == caller`、`header.recipient == mailbox` 和邮箱存在，不校验 `group_id` 成员关系。

结论：恶意服务器（可从 DB 读到 membership hash）或已注册成员可把消息渲染进受害者信任的群。注意：`blocked` 判断在 group 分支之后是**文档化行为**（`docs/00-decisions.md:100`、`docs/m1-status.md:97-99`：block 只作用于 1:1，群消息不受影响），不是缺陷；本次只增加发送者成员校验。

## 10. Android 明文/TOFU（S-5，严重度修正）

- `SynaApi.kt:174-176`：设置自定义 trust manager 后 `hostnameVerifier { _, _ -> true }`；`SynaApi.kt:583-597`：无 pin 且 `allowUnknown` 时接受任意有效证书。
- `SynaRepository.kt:537-551`：首次无 pin 时 `allowUnknownCertificate = allowTrustOnFirstUse`。
- `AndroidManifest.xml:23`：主 manifest `usesCleartextTraffic="true"`，不是 debug-only。
- `normalizeServerUrl` 对无 scheme 输入默认 `http://`。

修正：
- TOFU 本身是**已文档化设计**（`docs/deployment.md:116-117`、`docs/transport.md:3`），不算新漏洞；但应给出阻断式提示。
- `docs/transport.md:164-166` 只允许**开发构建**放行明文；release manifest 全局放行才是真实缺陷。
- `hostnameVerifier` 永远 true 在「证书指纹已固定」时影响有限（pin 强于 hostname），但首次 TOFU 时等于放弃主机名校验，应与指纹提示一起处理。

## 11. FFI 导出身份种子（S-8）

`ffi/src/lib.rs:75-85` 定义 `IdentitySecrets { signing_seed, dh_secret, identity_doc }`；`:872-878` 的 `secrets_for_storage()` 直接 `to_vec()` 导出。

对照 `docs/threat-model.md:34`：「core MUST enforce them and MUST NOT expose raw keys to Kotlin」。结论属实；属于纵深防御缺陷，不是可直接远程利用的漏洞。

## 12. 孤儿头像上传（S-9）

`server/src/api/avatars.rs:151-160`：先 `write_avatar_file`，再 `insert_group_avatar` 写入 pending 行；只有后续群状态提交时才清理「已提交的旧头像」。未提交的上传没有 TTL/配额清理。

结论：群 owner 可反复上传 2 MiB 未提交图片耗尽磁盘。severity 定为 Low–Medium 更合适（需要 owner 权限）。

## 13. 通知只取全局最新（R10）

`SynaDeliveryService.kt:74-108`：把所有服务器状态摊平，取 `messages.filter { !outgoing }.maxByOrNull { timestamp }`，只比较一个 `lastIncomingKey`。

结论：同一轮同步里两条新消息只提醒一条；服务启动瞬间的消息被当作 baseline 静默；只有一个通知 ID/PendingIntent。

## 14. 重试不幂等（R4）

`SynaRepository.kt:1345-1404`：`retryMessage` 先删除失败消息，再调用 `sendMessageLocked`/`sendPreparedBodyLocked`，后者生成新的 envelope ID 和新的消息 ID。

`server/src/store.rs:585-603` 只按 `envelope_id` 去重。

结论：发送成功但响应丢失时，重试会产生重复消息；群 fan-out 部分失败重试会对已收到成员重复。

## 15. 单锁包住网络 I/O（R2）

`SynaRepository.kt:2482-2499` 的 `pollOnceLocked` 在 `mutex.withLock` 内调用 `client.fetchEnvelopes`，并逐条解密、持久化；`persistLocked`（`:3345-3355`）每次都全量 `store.save`。

`SecureStateStore.kt:73-112` 每次保存都 JSON 序列化 + AES-GCM + `fd.sync()` + 原子替换。

结论：35s 的 OkHttp 超时会阻塞发送/切换；每条消息全量加密落盘。性能与闪存磨损问题属实。

## 16. 单 JSON blob、无迁移（R3）

`SecureStateStore.kt:34-112`：`state.bin` = magic + 单字节 version + nonce + ciphertext；`load()` 在 `version != FORMAT_VERSION` 时直接抛错，没有迁移链，也没有 last-good 副本。

结论：格式升级会使旧安装无法启动；这与 `docs/m1-status.md` 已列的「indexed encrypted database with migrations」一致，属于已知但未完成。

## 17. GUI 不自动重启（R12）

`server-gui/.../ServerSupervisor.kt:380-415`：`awaitExit` 在非主动停止时把 phase 置为 `FAULT`，记录错误，没有重启循环/退避。

结论：服务器崩溃后需人工点重启。

## 18. 无优雅关闭（R12）

`server/src/main.rs:102-114`：直接启动 axum serve，未监听 SIGTERM/SIGINT 做 graceful shutdown。

结论：停机时在途请求可能被中断；SQLite WAL 依赖进程退出恢复。

---

## 附：严重度调整建议

| 原 ID | 原严重度 | 建议 | 理由 |
| --- | --- | --- | --- |
| S-5 | High | Medium | TOFU 已文档化；核心问题是 release 明文与缺少阻断提示 |
| S-8 | Low | Medium | 违反威胁模型的硬性要求，但需要本地进程攻破才能利用 |
| S-9 | High | Low–Medium | 需要群 owner 权限，影响是磁盘耗尽 |
| S-2 | Medium | High | 单点即可让全服务器登录失败，成本极低 |
| S-3 | Medium | High | 任意注册成员即可无限写盘 |
| R2 | Critical | High | 是性能/可用性问题，不是数据泄露；但会显著影响体验 |
| R3 | Critical | High | 迁移缺失会在升级时「变砖」，但当前版本尚未发布 |
