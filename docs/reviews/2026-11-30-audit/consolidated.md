# 合并结论与优先级计划

> 主代理综合三份原始报告 + 外部设计评审，并完成代码抽查后的结论。
> 原始报告见 [functional-gaps.md](functional-gaps.md)、[security.md](security.md)、
> [tests-architecture.md](tests-architecture.md)；抽查证据见 [verification.md](verification.md)。
> 外部设计评审见 [../2026-11-30-design-review.md](../2026-11-30-design-review.md)，
> 其复核记录见 [design-review-verification.md](design-review-verification.md)。
> 已落地的修复与验证状态见 [p0-progress.md](p0-progress.md)。
> 当前状态（2026-12-01）：P0 全部完成，并额外完成通知路由、CBOR 严格 canonical、媒体索引、跨 ratchet 乱序、tombstone/幂等 Reset、邀请兑换 DoS 加固、TOFU 首用确认、回执/typing 默认关闭、owner re-sign、协议 padding、last-good 状态备份、Burn-after-reading、附件本地 at-rest 加密、setup-code Argon2 持久化、admission nonce/签名。并已把新群组切换到 MLS（OpenMLS 0.9.2，50+ 目标，单份群消息日志、KeyPackage、移除/自退）。剩余主要是旧 pairwise 群迁移、群组 burn、MLS 管理的 owner/admin 策略、拆锁/流式附件、Server GUI 邀请面和更大的注册 transcript。

## 0. 总体判断

- 密码学原语和访问控制整体扎实：未发现跨邮箱/跨群 IDOR、AEAD/KDF 误用、签名链缺失或 SQL 注入。
- **最高风险是发送管道非原子导致的 AES-GCM nonce 复用**（外部设计评审新增，已复核）：`encrypt → send → persist` 的顺序在进程死亡/群发部分失败/服务器切换后可能从旧链状态重新加密，复用同一 `(key, nonce)`。
- 其次是**ratchet 在 AEAD 验证前改写状态**、**资源/认证 DoS**、**密钥落盘**。
- 功能上最阻塞真实使用的是**服务器只能有 1 名成员**和**Reset 无法删除服务器身份**。
- 当前所有工作仍未提交；审查本身未改动任何生产代码。

---

## 1. 功能缺失（排除概念阶段）

| # | 问题 | 严重度 | 证据 | 影响 |
|---|---|---|---|---|
| 1 | **一个服务器只能加入 1 名成员**。邀请码是进程级一次性标志，用掉后无轮换、无多邀请、无 TTL；重启时只要已有成员就永久置为已用 | 严重 | `server/src/api.rs:630-665`、`159-162`；`OverviewScreen.kt:329` | 三人以上小圈子/五人群组旅程直接不可用 |
| 2 | **Reset account 不删除服务器身份**。只清本地，服务器仍注册旧身份，且无 `DELETE /v1/identity` 路由；确认框也没有输入确认 | 高 | `SynaRepository.kt:1683-1711`；`Home.kt:2493-2512`；`server/src/api.rs` 无该路由 | 服务器被永久孤立，无应用内恢复路径 |
| 3 | **成员无法退出群组**。只有 owner 能移除成员，没有 leave 事件/repository 方法 | 高 | `GroupChatScreen.kt:735-785`；`SynaRepository.kt:989-1010`；`server/src/api.rs:963-1003` | 成员只能卸载 App，仍在接收 fan-out |
| 4 | **Burn-after-reading 未实现**，只有发送即计时的 TTL（1h/1d/7d） | 高 | `Components.kt:82-89`；`SynaRepository.kt:1569-1578` | v1 隐私承诺只交付了一半 |
| 5 | **已读回执/输入状态强制开启**，无开关，与「默认关闭」决策相反 | 高（隐私） | `SynaRepository.kt:1407-1426,1467-1495`；`ChatScreen.kt:860` | 打开聊天即暴露已读，输入即暴露正在输入 |
| 6 | **改资料后会重复发放同一个 OPK**。每次上传 bundle 都 `reset_opk_served`，而 profile 同步复用旧 OPK | 高（协议） | `server/src/api.rs:781-782`；`ffi/src/lib.rs:998-1017` | 违反「MUST NOT return an OPK twice」，前向保密退化 |
| 7 | Chat Info 缺 media/files/links 索引 | 中 | `ChatScreen.kt:1035-1215` | 无法回找旧图片/文件 |
| 8 | 搜索只返回会话、不能定位到具体消息 | 低-中 | `Home.kt:1790-1835` | 长会话搜到也用不了 |
| 9 | Chat Info 的 Server 卡片不可点击，无法进入 Server Home | 低 | `ChatScreen.kt:1186-1214` | 文档化入口缺失 |
| 10 | 头像接口缺 ETag/304/private cache 头 | 低 | `api/avatars.rs:98-104,199-205` | 重复下载、浪费流量 |

**明确排除（概念/后续范围）**：群邀请链接、admin 角色、OS push、全服务器同时 WebSocket、客户端删除服务器、通知分组、恢复/多设备、截图保护、流式附件、Unicode 归一化。

---

## 2. 安全漏洞

| ID | 严重度 | 问题 | 证据 | 攻击路径 |
|---|---|---|---|---|
| S0 | **严重** | **发送管道非原子导致 nonce 复用**：`encrypt → send → persist`（1:1）与"循环发送、最后落盘"（群发）；进程死亡/切换服务器/群发部分失败后从旧链状态重新加密，复用同一 `(message_key, nonce)` | `SynaRepository.kt:1290-1337,1797-1819,3345-3355`；`core/src/session.rs:704-710` | 两条不同密文同 key/nonce → 明文 XOR、GCM 认证密钥 H 可恢复、可伪造该消息密钥下的密文 |
| S1 | **高** | **Ratchet 在 AEAD 验证前就改写状态**：`root_key`、`recv_chain`、`recv_n`、`send_chain` 先提交，然后才 `key.open()`；失败后会话无法恢复 | `core/src/session.rs:268-317` | 恶意服务器/已注册成员注入带新 `ratchet.dh_public` 的伪造包，或重放旧包 → 持久化 1:1 DoS + 消息丢失 |
| S2 | 高 | **全局 128 个 nonce 的无认证池**，任何人可刷 `/v1/server` 挤掉所有待用 nonce | `server/src/api.rs:264-291,572-573,1328-1329` | 一次刷满即让全服务器登录失败 |
| S3 | 高 | **邮箱无上限、无 TTL、无发送限速**；单条最大 2 MiB | `server/src/store.rs:564-612`；`api.rs:786-818` | 任意注册成员可无限写磁盘/内存；`fetch` 每次 50 条可把百 MB 灌给客户端 |
| S4 | 中 | **Bearer token 明文存库、无吊销**；与协议「stored hashed」矛盾 | `server/src/store.rs:520-560` | 备份/只读 DB 泄露即 24h 全权限；重新认证不失效旧 token |
| S5 | 中 | **Release 构建允许明文 HTTP**；首次 HTTPS 是 TOFU 且无阻断提示；`hostnameVerifier` 永远 true | `AndroidManifest.xml:23`；`SynaApi.kt:155-176,583-597` | 首次连接可被中间人；TOFU 本身有文档依据，但 release 明文放行不是 |
| S6 | 中 | **群消息不校验发送者是否为当前成员**（block 在 group 分支之后是文档化行为：block 只作用于 1:1，群消息不受影响） | `SynaRepository.kt:2733-2737,3121-3135` | 已注册成员/恶意服务器可把消息塞进受害者信任的群并显示为群消息 |
| S7 | 中 | **setup/invite 码永不过期、无尝试上限** | `server/src/api.rs:159-174,609,634` | 与协议「15 分钟/7 天、Argon2id、attempt count」不符；泄露即长期有效 |
| S8 | 中 | **FFI 把长期身份种子导出给 Kotlin**（`signing_seed`/`dh_secret`） | `ffi/src/lib.rs:75-85,872-878` | 违反威胁模型「MUST NOT expose raw keys to Kotlin」；进程被攻破即永久身份冒用 |
| S9 | 中 | **孤儿头像上传无上限**：先写文件/行，只有已提交的旧头像会被删 | `api/avatars.rs:151-160`；`server_avatars.rs:53-61` | 群 owner 反复上传 2 MiB 未提交图片即可耗尽磁盘 |
| S10 | 低 | 密钥比较非常量时间 | `api.rs:609,634`；`blobs.rs:124` | 理论上可做前缀时序侧信道 |
| S11 | 低 | 接受 prekey ID 0 | `core/src/prekey.rs:215-245,390-405` | 转录歧义，非直接绕过 |
| S12 | Info | 未设 `FLAG_SECURE` | `AndroidManifest.xml:40-44` | 截图/最近任务泄露明文 |

**已复核为健壮的领域**：认证转录绑定 server_id/双方 nonce/exporter；邮箱 fetch/ack 校验 `caller == mailbox`；群读/头像需成员，群管理/服务器资料需 owner；blob grant 校验所有权；AEAD 每消息 nonce + header AAD；X3DH 转录绑定双方身份文档与预密钥；群状态 owner 签名 + previous-hash/epoch/revision 链；`#![forbid(unsafe_code)]`；无 SQL 字符串拼接/路径穿越。

---

## 3. 可靠性与测试

- **发送无 outbox**：消息先 `SENDING` 但不落盘，加密后直接发送，最后才保存；重试会删除旧消息重新加密（`SynaRepository.kt:1345-1404`）。这是 S0 的根因，也是重复投递的原因。
- **单把全局 mutex 包住网络 I/O + 全量状态 fsync**：`SynaRepository.kt:2482-2535,3345-3356`。35s OkHttp 调用会阻塞发送/切换；每条消息都全量 JSON 加密+fsync，卡顿和闪存磨损明显。
- **事件流与服务器切换存在竞态**：`eventJob` 在锁外读取 `api`/`current`，切换期间可能用旧 token 重连或把轮询投到错误状态（`SynaRepository.kt:2638-2687`）。
- **持久化是单个加密 JSON blob，无迁移链**：`SecureStateStore.kt:34-112`；版本不符直接拒绝，格式一改就「变砖」，且没有 last-good 回滚。
- **附件明文落盘**：下载解密后直接写 `filesDir/attachments/<blobId>`（`SynaRepository.kt:887-895`），上传时也写明文（`:1205`）。
- **通知只取所有服务器里最新的一条**：`SynaDeliveryService.kt:74-108`，同一轮同步两条消息只提醒一条，服务启动瞬间的消息会被静默基线化。
- **服务器 SQLite 单连接 + 无 `user_version` 迁移**：`server/src/store.rs:107-249`；rusqlite 在 tokio worker 上串行阻塞，DDL 每次打开都跑。
- **GUI 崩溃后只进 FAULT，不自动重启**：`ServerSupervisor.kt:380-415`；服务器 main 也缺优雅关闭。
- **测试盲区**：`SynaRepository.kt` 3,430 行 **零 JVM 测试**；`SecureStateStore`、`SynaDeliveryService` 无测试；服务器缺认证失败矩阵、并发、迁移、限流测试。GUI 的 `ReachabilityProbeTest` 在未设 URL 时直接 return，等于假通过。

---

## 4. 下一步计划

### P0 —— 首次真实部署前必须修

1. **发送原子化 + outbox（S0）**：核心库提供 `PendingCiphertext`（`prepare → persist → send`，失败重发同一密文）；Android 持久化 outbox，重试不重新加密；群发按成员记录已成功状态。测试：`crash_after_send_before_persist_does_not_reuse_nonce`、`group_partial_failure_retry_is_idempotent`、`retry_resends_same_ciphertext`。
2. **S1 Ratchet 事务化**：`core/src/session.rs` 改为克隆状态 → 验证 AEAD → 提交；认证前不消费 skipped key。加 3 个回归测试（篡改包后会话仍可用、重放不推进、伪造 ratchet 头不污染）。
3. **群发送者成员校验（S6）**：`SynaRepository.processGroupRatchetLocked` 先查 `group.members` 再做 blocked/解密；服务端同步校验 group_id 与成员关系。
4. **邀请/成员模型**：`server/src/api.rs` + `store.rs` 做多邀请（TTL/max_uses/吊销），GUI 加「创建邀请」；`Onboarding.kt` 保持现有兑换。
5. **`DELETE /v1/identity` + Reset 流程**：服务端做 owner/群前置检查与 tombstone；`SynaRepository.resetAccount()` 先调删除再本地清空；`Home.kt` 加输入确认。
6. **Token 哈希化 + 吊销**：`store.rs` 存 SHA-256/HMAC，常量时间比较；重新认证轮换旧 token；DB/WAL 设 `0600`。
7. **认证抗 DoS**：替换全局 nonce 池（无状态 HMAC 或按身份/IP 分桶）+ `/v1/server`、`/v1/auth`、邀请接口限流。
8. **信封配额**：1 MiB + 16 KiB 上限、每邮箱条数/字节配额、TTL 清理、发送限速。
9. **Android 网络姿态**：release 禁明文；TOFU 首连给阻断式警告；保留指纹固定。

### P1 —— v1 完整体验

10. **填充（发布前决策）**：按 `protocol.md` §6 的 12 级桶实现；上线后再加是破坏性变更。
11. **跨 ratchet 乱序**：实现 `previous_chain_length` 的旧链跳过密钥 + `used_ratchet_pubs` 重放防御。
12. **CBOR 严格 canonical 解码**：拒绝重复键、非最短整数编码，使"原始字节 == canonical"成为不变量。
13. **附件本地二次加密**：用 Keystore 派生密钥加密 `filesDir/attachments`。
14. Burn-after-reading（协议 + 回执 + 双端到期）。
15. 回执/输入状态改为默认关闭、可开启。
16. 成员退群（签名 leave 事件 + 服务端成员授权路径）。
17. OPK 只在真正变化时重置；补「资料更新后连续取两次 bundle」回归测试。
18. 通知路由：持久化已通知消息 ID，按会话/服务器分组。
19. 持久化迁移：版本化迁移链 + last-good 备份；持久化失败进入 FATAL。
20. Chat Info 媒体/文件/链接索引 + 搜索消息锚点。
21. 联系人密钥 TOFU pinning / 变更阻断提示（可从 P2 提前）。

### P2 —— 质量与方向性

22. GUI 崩溃自动重启（指数退避/次数上限）、`/healthz` 改就绪探针、优雅关闭。
23. 服务端结构化错误日志 + request ID；连接池 + `BEGIN IMMEDIATE`；ALPN/HTTP2；定时 blob GC。
24. FFI 错误路径/并发测试；CBOR/envelope/group 的 proptest/fuzz。
25. 头像 ETag/304、`FLAG_SECURE`、`Chat Info` Server 卡片跳转。
26. 身份模型演进（可轮换密钥 + 签名链）、`GroupCipher`/MLS 评估、PQ 抽象（`kdf_root` 输入改字节串、SUITE 参与派生）。
27. 全局 5000 条消息上限的归档/导出策略。

---

## 5. 建议的验证命令

```bash
cargo fmt --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
cd android && ./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
cd server-gui && ./gradlew test
```

P0 每项完成后应至少新增对应的 Rust/Android 单元或集成测试，并在两台中继 + 两台模拟器上回归：邀请多人、群组三人互通、Reset 后重新认领、切换服务器、后台同步。S0 还需要专门的故障注入测试：在 send 成功后、persist 前模拟进程终止，重启后重试并断言没有相同 nonce 的第二条密文。
