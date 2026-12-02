# P0 实施进度（2026-11-30）

> 本文件记录审计后第一批 P0 修复的实际落地状态，便于上下文压缩后恢复。
> 所有改动仍未提交。

## 已完成

| 项 | 状态 | 主要文件 | 测试 |
|---|---|---|---|
| S1 Ratchet 事务化 | ✅ | `core/src/session.rs`、`core/tests/session_resilience.rs` | 7 个回归测试；`cargo test -p syna-core` 71+7 通过 |
| S0 发送原子化/outbox | ✅ | `android/.../data/Models.kt`、`SynaRepository.kt` | 所有 `encrypt*` 调用点先落盘再发送；当前 433 个 Android JVM 测试通过 |
| S6 群发送者成员校验 | ✅ | `SynaRepository.kt`、`Models.kt`（`StoredGroup.hasMember`） | `ModelsTest.groupMembershipCheckUsesCurrentSignedMembers`；额外校验 `epoch` |
| S4 Token 哈希/轮换/DB 权限 | ✅ | `server/src/store.rs`、`api.rs` | 6 个 store 单元测试 + 3 个集成测试；升级时清除旧明文 token |
| S5/S12 Android 网络姿态 | ✅ | `AndroidManifest.xml`、`debug/AndroidManifest.xml`、`MainActivity.kt`、`SynaApi.kt`、`Onboarding.kt`、`Home.kt` | release 禁明文；无指纹的 HTTPS 首连必须显式勾选 trust-on-first-use；debug/release manifest 合并验证；`testDebugUnitTest` + `assembleDebug` + `lintDebug` 通过 |
| S2 Auth nonce DoS | ✅ | `server/src/api.rs` | 无状态 HMAC nonce + 5 分钟 TTL + 有界重放缓存（8192，满则 503）；flood/replay/expiry 测试 |
| S3 信封 TTL/配额/限速 | ✅ | `server/src/store.rs`、`api.rs` | 30 天 TTL、1 MiB 单条上限、1 GiB/身份队列、100k 条数上限、200 burst / 300/min 发送桶；11 个 DoS/配额测试 |
| Reset account（`DELETE /v1/identity`） | ✅ | `core/src/deletion.rs`、`ffi/src/lib.rs`、`server/src/api.rs`、`store.rs`、`SynaApi.kt`、`SynaRepository.kt`、`Home.kt` | 9 个服务端集成测试；fresh 签名 + bearer；owner/group 前置检查；typed RESET + 设备凭据 |
| 多邀请/多成员 admission | ✅ | `server/src/api.rs`、`store.rs`、`SynaApi.kt`、`SynaRepository.kt`、`SettingsSheets.kt` | 15 个服务端集成测试；owner 创建/列表/撤销；Argon2id；原子 uses；Android Invites 对话框已实测 |
| 邀请兑换 DoS 加固 | ✅ | `server/src/api.rs`、`store.rs`、`server/tests/invites.rs` | 候选查询后释放 DB 锁；spawn_blocking + semaphore(2)；code/bundle 上限；30/min 全局 + per-invite 限流；flood 测试 |
| 群成员退群 | ✅ | `core/src/group.rs`、`core/tests/group_leave.rs`、`ffi/src/lib.rs`、`server/src/api.rs`、`store.rs`、`GroupChatScreen.kt`、`SynaRepository.kt` | 6 个 core 测试 + 7 个 server 集成测试 + FFI leave-transition 测试；成员退群、owner 前置、tampered/replay、零成员删除 group mirror；Android 已实测 |
| Auth 重放缓存限流 | ✅ | `server/src/api.rs`、`server/tests/auth.rs` | 每身份 20 burst / 60/min；限流请求不消费 nonce；flood/replay/expiry 测试 |
| Setup code 加固 | ✅ | `server/src/api.rs`、`store.rs`、`server/tests/*` | 常量时间比较、15 分钟 TTL、10 次错误锁定；Argon2id salt/hash/created_at 持久化，未 claimed 重启轮换；locked/expired 在任何 Argon2 前短路；global 10 burst/10 min |
| CBOR 严格 canonical | ✅ | `core/src/cbor.rs`、`identity.rs`、`envelope.rs` | 重复键/非最短整数/不定长/乱序 map 全部拒绝；protocol-level 测试 |
| 回执/输入状态默认关闭 | ✅ | `Models.kt`、`SynaRepository.kt`、`SettingsSheets.kt` | 默认 false；Settings 可开启；未开启时不发送回执/typing |
| 通知路由 | ✅ | `NotificationSelector.kt`、`SynaDeliveryService.kt` | 7 个 JVM 测试；逐条/逐会话通知、启动窗口、mute/visibility、按 server 隔离、有界去重 |
| Chat Info 媒体/文件/链接 | ✅ | `MediaIndex.kt`、`MediaSections.kt`、`ChatScreen.kt`、`GroupChatScreen.kt` | 5 个 JVM 测试；本地缩略图/全屏查看、文件下载/打开、链接提取复制 |
| 跨 ratchet 乱序/重放 | ✅ | `core/src/session.rs`、`core/tests/session_resilience.rs` | `previous_chain_length` 旧链 skip key、used ratchet pubs(256)、事务性提交；4 个回归测试 |
| Tombstone / 幂等 Reset | ✅ | `server/src/api.rs`、`store.rs`、`SynaApi.kt`、`SynaRepository.kt`、`SecureStateStore.kt` | deleted_identities tombstone、旧 bundle 拒绝重注册、无 bearer 签名重试 204、14 个 delete 测试 |
| Owner re-sign / 成员发现 | ✅ | `core/src/group.rs`、`ffi/src/lib.rs`、`SynaRepository.kt` | 成员退群后 owner 自动 re-sign 成 owner-signed state；新成员通过 owner bundle 自动发现并验证 group；E2E rename 成功 |
| 持久化迁移 + last-good 备份 | ✅ | `StateMigrations.kt`、`SecureStateStore.kt` | 版本化 JSON 迁移链（v1→v2 补 activeServerId/serverStates）、拒绝未来/非法版本且不降级到旧备份、未知字段仅迁移期透传；`state.bin.prev` 写入/回退；5 个 JVM 测试 |
| 协议 padding | ✅ | `core/src/session.rs` | 12 级桶 512B..1MiB；AEAD 前填充、认证后校验去除；桶边界/异常 padding/超大拒绝；E2E `PaddedHello` 成功 |
| Burn-after-reading | ✅ | `core/src/message_body.rs`、`ffi/src/lib.rs`、`Models.kt`、`SynaRepository.kt`、`Components.kt`、`ChatScreen.kt` | 8s/30s/2m；TTL/burn 互斥；首次读取设到期并强制回执；1:1 双端 8s 到期删除；群聊实现见下方群组 burn 行 |
| 本地搜索消息级结果 | ✅ | `data/Search.kt`、`Home.kt`、`ChatScreen.kt`、`SynaApp.kt` | 3 个 JVM 测试；文本/附件名匹配、上下文片段、按时间倒序、50 条上限；点击结果定位到对应消息 |
| 消息裁剪保护 outbox | ✅ | `Models.kt`、`ModelsTest.kt` | 裁剪到 5000 条时保留仍有 pending outbox 的消息，避免重试丢失 |
| 附件缓存收紧 | ✅ | `LocalAttachmentStore.kt`、`SynaRepository.kt`、`MediaSections.kt` | 启动时后台迁移遗留明文；后台/关闭会话时清空 `cache/syna-open`；Files 行改为点击时才 materialize；损坏 `.enc` 会删除并允许重新下载；写入加密文件后清掉遗留明文 |
| 单 owner DB 约束 | ✅ | `server/src/store.rs`、`api.rs` | 部分唯一索引保证 role=owner 只有一行；第二 owner 返回 `409 server already claimed`；store 回归测试 |
| 附件本地加密 | ✅ | `LocalAttachmentStore.kt`、`SynaRepository.kt`、`ChatScreen.kt`、`VoiceContent.kt`、`MediaSections.kt`、`file_paths.xml` | AES-256-GCM Keystore key、`attachments/<blobId>.enc`、AAD 绑定 blob id；UI 按需解密到 `cache/syna-open`；1 小时缓存清理；篡改/错 key/错 id 拒绝；11 个测试 |
| Burn 复核修复 | ✅ | `SynaRepository.kt`、`ChatScreen.kt`、`SynaApp.kt`、`Components.kt` | 仅可见消息启动 burn；后台/信息页不启动；burn 回执只含 burn ID；重试沿用原 burn/TTL；burn/read 回执轮询重试；burn 可单独 Off；聊天页 700ms 清扫过期 |
| OPK 重复下发回归 | ✅ | `server/src/api.rs`、`server/tests/e2e.rs` | 仅当 OPK 实际变化才重置 delivery；profile 重传同一 bundle 后再次 fetch 仍为 SPK-only |
| MLS commit 权限 | ✅ | `server/src/api.rs`、`server/tests/mls.rs` | group log 的 `commit`/`welcome` 仅 group owner 可提交；普通成员只能发 application/proposal；新增 403 回归测试 |
| MLS commit owner 强制 | ✅ | `core/src/mls.rs`、`ffi/src/lib.rs`、`SynaRepository.kt`、`core/tests/mls.rs` | 新增 `process_message_for_group_authorized`：Commit 的 MLS sender 必须等于 signed group owner，否则在 merge 前拒绝且 epoch 不变；Android 所有 group-log 处理都传 owner ID；服务器仍无法解密区分 kind，客户端兜底 |
| 群组附件/语音 burn | ✅ | `SynaRepository.kt` | group image/file/voice 的 `MessageBody` 现在写入 burnAfterReadMs；失败重试保留原始 burn；实测 B 收到图片后约 8s 消失，A 保留发送副本 |
| Burn 过期硬过滤 | ✅ | `Models.kt`、`Search.kt`、`MediaIndex.kt` | incoming group burn 24h fallback；`messagesFor`/unread/lastMessage/search/image/file/link 均过滤已过期消息；新增 3 个 JVM 测试 |
| 群 owner 封禁保护 | ✅ | `store.rs`、`api.rs`、`SynaApi.kt`、`SettingsSheets.kt` | 封禁任何 group owner 返回 `409 group_owner_cannot_be_banned`，避免把群变成不可管理状态；服务端测试覆盖 |
| MLS 存储配额/限速 | ✅ | `server/src/store.rs`、`api.rs`、`server/tests/mls.rs` | 每群 10,000 行 / 256MiB 上限；group post 与 KeyPackage 上传复用发送桶；每身份 1,000 个 live KeyPackage；新增 quota 测试 |
| 备份 fail-closed | ✅ | `server/src/backup.rs`、`docs/backup.md` | TLS 缺少 key/cert 直接失败；拒绝 destination 位于源树内；拒绝 symlink/special file；DB/文件 fsync；manifest 增加 database_sha256；实测热备份 TLS 包含与哈希一致 |
| Auth ban 探测顺序 | ✅ | `server/src/api.rs`、`server/tests/bans.rs` | ban 检查移到签名验证之后；无签名探测不再泄露 banned 状态；真实 banned 身份仍得到稳定 403 |
| 资料队列隐私/重试 | ✅ | `SynaRepository.kt` | hidden/blocked 联系人不入队；block 时移出队列；4xx 永久失败终止重试；资料变更会标记所有已保存服务器的 `profileSyncPending`，切换后补发 |
| 通知重启清理 | ✅ | `SynaDeliveryService.kt` | 服务启动时清理本包残留的 group 通知，避免进程死亡后旧 sender/隐私设置继续显示 |
| 群 admin 角色 | ✅ | `core/src/group.rs`、`server/src/api.rs`、`store.rs`、`GroupChatScreen.kt`、`SynaRepository.kt` | RoleChange 8；owner 提升/降级 admin；admin 可 add/remove member/rename/photo，不能管理 admin/owner/transfer；admin-signed state 与 MLS commit 权限；Group Info 角色 UI |
| 群邀请 admin 委派 | ✅ | `server/src/api.rs`、`store.rs`、`SynaRepository.kt`、`GroupChatScreen.kt`、`Models.kt` | owner/admin 可创建/列出/撤销邀请、审批/拒绝 join request；普通成员 403；admin 批准后走 admin-signed state + KeyPackage/MLS add；owner 专属 role/transfer/delete 不变；新增 admin 邀请生命周期测试 |
| 群邀请链接 | ✅ | `server/src/store.rs`、`api.rs`、`SynaApi.kt`、`SynaRepository.kt`、`GroupChatScreen.kt`、`Home.kt` | Argon2id 邀请、TTL/uses/revoke、join-request 待审批队列、owner 批准后走 KeyPackage/MLS add；`syna://group` 解析/扫码/粘贴；服务端邀请生命周期/限流/并发上限测试覆盖 |
| 群 owner 移交 | ✅ | `core/src/group.rs`、`ffi/src/lib.rs`、`server/src/api.rs`、`store.rs`、`GroupChatScreen.kt`、`SynaRepository.kt` | GroupAction TransferOwner；旧 owner 签名+新 owner 状态验证；旧 owner→Admin、新 owner，群名/头像/MLS 密钥不变；Group Info transfer picker/TRANSFER；server commit 权限立即切换 |
| UnifiedPush OS push | ✅ | `server/src/api.rs`、`store.rs`、`push*`、`SynaPushService`、`SynaDeliveryService.kt` | `PUT/DELETE /v1/push` endpoint 注册；SSRF 校验/限流/合并；wake 无正文；Android distributor 可用时 push 唤醒，否则 WebSocket/REST；失败不影响消息入队 |
| 审计3 P0/P1 修复 | ✅ | `EncryptedStateDatabase.kt`、`StateMessageRows.kt`、`SynaRepository.kt`、`SynaApi.kt`、`server/src/api/blobs.rs`、`core/src/group.rs` | SQLite snapshot 最终事务同步/回退、Keystore HMAC payload_hash、TLS serverPub 派生校验、completeBlob 409 恢复、staging/hash/cleanup、legacy blob 流式+16MiB cap+限流、complete 重算 chunk hash、admin bootstrap 校验；消息增量保存 AAD 版本回归；Rust 487/Android 433 |
| 附件取消/配额回收 | ✅ | `server/src/api/blobs.rs`、`store.rs`、`SynaApi.kt`、`SynaRepository.kt` | `DELETE /v1/blobs/{id}`：upload token 取消未完成上传、owner 可删未授权 blob；granted blob 永不删除；chunk 行/目录/临时文件/最终文件清理，配额立即释放；Android 放弃/永久失败/TTL pruning 时 best-effort cancel；12 个 JVM 测试 |
| SQLite SIGKILL 测试 | ✅ | `androidTest/.../EncryptedStateDatabaseProcessKillInstrumentedTest.kt`、`StateCrashWriterService.kt` | 独立 `:state_crash` 进程在首个 server batch 提交后、最终 snapshot/meta 事务前被 SIGKILL；重开 DB 后 `save_in_progress=1`，live 为部分 B/C，promotion 恢复 baseline A/C，live/snapshot 一致；8/8 instrumentation |
| SQLite instrumentation | ✅ | `androidTest/.../EncryptedStateDatabaseInstrumentedTest.kt`、`android/app/build.gradle.kts` | 真实 Android SQLite：首存/增量消息 AAD/WAL close-reopen/删除不复活/坏行快照提升/卡住 save_in_progress/schema markers；基础套件 7/7 + 独立进程 SIGKILL 1/1，合计 8/8（API 35 emulator） |
| 审计3 P2 修复 | ✅ | `server/src/api.rs`、`store.rs`、`SynaRepository.kt`、`GroupChatScreen.kt` | push wake 去除稳定 mailbox/group ID；注册事务内复查 ban/身份、注册限流、10 次/7 天失败退休；Android push memo 失效恢复；approved-but-not-added join request 显示 Retry add |
| 消息级加密索引 | ✅ | `StateMessageRows.kt`、`EncryptedStateDatabase.kt`、`StatePayloads.kt` | SQLite v2 每 ChatMessage 加密行 + server/peer/timestamp/expiry 索引；v1→v2 迁移、diff、snapshot、AAD/元数据校验；15+ tests |
| SQLite 加密状态库 | ✅ | `SecureStateStore.kt`、`StateMigrations.kt` | `secure/state.db`：meta + per-server 加密行、AAD 绑定、WAL/FULL、事务、per-server hash diff、state.bin 迁移、snapshot last-good、future version 拒绝；23 个测试 |
| 服务器 owner 移交 | ✅ | `core/src/owner_transfer.rs`、`ffi/src/lib.rs`、`server/src/api.rs`、`store.rs`、`SettingsSheets.kt`、`SynaRepository.kt` | `POST /v1/owner/transfer` + `GET /v1/me`；原子 role 交换；Android 立即降级/30s 内升级；A→B→A 真机 E2E 通过，B 获得 owner 菜单/A 失去 owner 菜单 |

| 通知 Mark read/Archive | ✅ | `SynaDeliveryService.kt`、`NotificationActionReceiver.kt`、`NotificationActionPolicy.kt`、`AndroidManifest.xml` | 通知 child 增加 Mark read/Archive；active-server/会话校验；archive 失败保留通知；8 个 JVM 测试 |
| 语音播放改进 | ✅ | `VoiceContent.kt`、`VoiceFormatting.kt` | 进度/拖动 seek/1x-1.5x-2x/单实例播放/失败提示/无障碍语义；4 个 JVM 测试 |
| 图片查看器 | ✅ | `PhotoViewer.kt`、`MediaSections.kt` | 双指缩放/平移/双击 1x-2.5x/Back 先复位；SAF 保存解密图片和 FileProvider 分享；9 个 JVM 测试 |
| Share contact | ✅ | `Home.kt`、`ContactShareTest.kt` | 1:1 长按 Share contact；分享文本只含昵称/名称 + `syna:` ID；控制/bidi/换行清理、120 code point；6 个测试 |
| 定时静音 | ✅ | `Models.kt`、`SynaRepository.kt`、`NotificationSelector.kt`、`ChatScreen.kt`、`GroupChatScreen.kt`、`Home.kt` | `mutedUntilByPeer` per-server；Off/1h/8h/1w/Always；过期 lazily 生效；通知抑制/恢复、Home 图标、legacy 迁移；MuteStateTest 覆盖边界/snapshot/selector |
| 置顶消息 | ✅ | `Models.kt`、`SynaRepository.kt`、`ChatScreen.kt`、`GroupChatScreen.kt`、`Components.kt` | 每会话最多 20 条本地 pin；header 计数/banner、pinned sheet、jump/unpin、目标删除/过期/裁剪自动清理；仅本地不同步；243 Android 测试包含 PinnedMessagesTest |
| 桌面图标切换 | ✅ | `AppIconManager.kt`、`SettingsSheets.kt`、`AndroidManifest.xml`、`res/mipmap-*` | 6 套真实图标 alias（默认 Black Melting）；adaptive/legacy 资源、Settings 预览、先启用后禁用、manifest 校验；11 个测试 |
| 1:1 聊天导出 | ✅ | `ChatScreen.kt`、`ChatExport.kt` | Chat 菜单 Export chat；SAF 选文件、明示明文警告；流式纯文本 transcript、附件仅文件名、编辑标记；9 个测试 |
| 动态会话快捷方式 | ✅ | `LauncherShortcuts.kt`、`LauncherShortcutPublisher.kt`、`MainActivity.kt`、`SynaApp.kt`、`shortcuts.xml` | 最近 4 个会话动态快捷方式；跨服务器打开、冷启动、ID 校验/标签清理；静态 Chats/Contacts fallback；8 个测试 |
| 扫码体验 | ✅ | `QrScanner.kt` | Syna ID/invite 提示、禁用条码图片保存、缺权限/超时/启动失败 `lastError`；5 个测试；ZXing 无用户手电筒按钮 |
| 置顶会话 | ✅ | `Models.kt`、`Home.kt` | `Settings.pinnedConversationKeys` per-server key；置顶排序/图标/长按 Pin-Unpin，100 上限；4 个 JVM 测试 |
| 联系人昵称 | ✅ | `Models.kt`、`Home.kt`、`ChatScreen.kt` | 每服务器独立昵称、60 scalars/160 bytes、控制/bidi/surrogate 拒绝；Home Set/Clear，displayNameFor 同步聊天头/搜索/回复/通知 |
| 存储管理 | ✅ | `SettingsSheets.kt`、`StorageUsage.kt` | Settings Storage 区显示加密附件/临时媒体/缓存/状态占用；只清 `cache/`，不动 files/keys；8 个测试 |
| 语音录制体验 | ✅ | `VoiceRecordSheet.kt`、`VoiceRecording.kt` | 实时振幅、暂停/继续、500ms 提示、取消确认、权限 rationale/settings、5 分钟自动发送；7 个测试 |
| 聊天内搜索 (1:1/群聊) | ✅ | `ChatScreen.kt`、`InChatSearch.kt`、`GroupChatScreen.kt`、`GroupInChatSearch.kt` | 当前解密消息/附件名搜索、定位高亮、空状态、Back 层级；1:1 7 个 + 群聊 8 个测试 |
| Ratchet/SESSION_INIT KAT | ✅ | `core/tests/ratchet_vectors.rs` | X3DH SK/TH_pre/session_id、初始 root/chain、第一条及三条 DH ratchet 序列、状态序列化哈希、wrong AAD/replay/tamper 拒绝；6 个测试 |
| Wire 格式 KAT | ✅ | `core/tests/wire_vectors.rs` | MessageBody/Envelope/AAD/Receipt 固定向量 + 篡改/非 canonical 拒绝；11 个测试 |
| Server GUI 定时备份 | ✅ | `server-gui/**` | 持久化 interval/retention 配置；GUI+relay 运行时定时备份；只清理匹配 `syna-backup-*` 且有 manifest 的目录；失败不停止 relay；84 个 GUI 测试 |
| Server GUI 恢复 | ✅ | `server-gui/**` | 校验 manifest/SHA-256/TLS、安全备份、停止服务后原子恢复四棵树、按需重启；19 个新测试 |
| TLS pin 轮换恢复 | ✅ | `SynaApi.kt`、`SynaRepository.kt`、`SynaApp.kt`、`SettingsSheets.kt` | 证书变化时无凭据 `/v1/server` 探测 + server ID/签名校验；显示 old/new SHA-256，TRUST 后 re-pin；identity 变化只允许移除/重加；11 个测试 |
| Android release 打包 | ✅ | `android/app/build.gradle.kts`、`proguard-rules.pro`、`.github/workflows/**`、`docs/release.md` | 环境签名、R8/shrink、versionCode/Name 单一来源、release manifest 校验、unsigned APK/AAB、CI；APK/AAB 实际产出 |
| Server GUI 安装包 | ✅ | `server-gui/build.gradle.kts`、`ServerBinaryResolver.kt`、docs | DMG/MSI/DEB 配置，bundled relay + executable，verifyReleaseArtifacts；macOS DMG 69MB 实测 |
| 流式/断点附件 | ✅ | `core/src/blob.rs`、`ffi/src/lib.rs`、`SynaApi.kt`、`LocalAttachmentStore.kt`、`SynaRepository.kt` | 256KiB 流式加解密、分块上传/status/complete/Range、持久化 resume、v2 本地加密格式、进度；服务端 chunk API 同步补齐 |
| 严格 v1 解码 | ✅ | `core/src/cbor.rs`、`message_body.rs`、`envelope.rs`、`group.rs`、`prekey.rs` | 未知字段拒绝、envelope v1 sig=null、拒绝 type 5、嵌套 key 校验；406 Rust 测试 |
| 服务端审计日志 | ✅ | `server/src/store.rs`、`api.rs`、`server_profile.rs`、`server/tests/audit.rs` | `audit_log` 记录 invite/ban/owner transfer/profile/identity delete；owner-only `GET /v1/audit?limit`；10k 保留；不含消息/密文/token/邀请码；175 server 测试 |
| Server GUI 本地化 | ✅ | `server-gui/**` | 387 个 key 英/中，System 语言、配置文件持久化、即时切换；95 GUI 测试 |
| 控制消息 KAT | ✅ | `core/tests/control_vectors.rs` | reply/image-reply/6 reactions/edit/plain 固定向量 + 非 canonical/非法字段负例；14 tests |
| 群系统消息 UI | ✅ | `core/src/group.rs`、`ffi/src/lib.rs`、`SynaApi.kt`、`Models.kt`、`SynaRepository.kt`、`GroupChatScreen.kt` | 拉取并验证事件历史；系统行 added/left/renamed/photo；签名/actor/group 校验、per-server 持久化、500 条上限；Android 298 测试 |
| 群事件历史 API | ✅ | `server/src/store.rs`、`api.rs`、`server/tests/groups.rs` | `group_event_log`（每群单调 event_seq、1000 条上限）；create/update/leave 同事务追加；`GET /events/history?after_event_seq&limit` 成员分页；删除群清理；166 server 测试 |
| 服务端保留/群配额 | ✅ | `server/src/api.rs`、`store.rs` | 组日志 180 天可配置保留、每 5 分钟/追加时有界清理；每身份 100 个 live group；161 server 测试 |
| Share into Syna | ✅ | `MainActivity.kt`、`SynaApp.kt`、`ShareTargetSheet.kt`、`AndroidManifest.xml` | text/plain + 单张图片/文件 ACTION_SEND；8k/16k 截断、content:// 校验/25MiB、联系人群选择；17 个测试 |
| 草稿 + 转发 | ✅ | `Models.kt`、`SynaRepository.kt`、`ChatScreen.kt`、`GroupChatScreen.kt`、`Components.kt`、`SynaApp.kt`、`Home.kt` | `draftsByPeer` per-server 草稿、Home Draft 预览、300ms debounce、发送清空；长按 Forward 单选联系人/群，文本和附件转发（已上传附件复用 grant）；5 个 JVM 测试 |
| 消息编辑 | ✅ | `core/src/message_body.rs`、`ffi/src/lib.rs`、`Models.kt`、`SynaRepository.kt`、`ChatScreen.kt`、`GroupChatScreen.kt` | MessageBody kind 6 edit（target<=96B、text<=8k/16k）；1:1 protocolId / group mls:gid:seq；持久化编辑队列、永久失败回滚、edited 标记；测试覆盖 round-trip/边界/legacy/UI helpers |
| 表情回应 | ✅ | `core/src/message_body.rs`、`ffi/src/lib.rs`、`Models.kt`、`SynaRepository.kt`、`ChatScreen.kt`、`GroupChatScreen.kt`、`Components.kt` | MessageBody kind 5 reaction（target <=96B、固定 6 emoji）；1:1 protocolId / group `mls:gid:seq`；持久化队列、收到不落聊天行、chips/无障碍；9 个 JVM 测试 |
| 通知权限健康 | ✅ | `SettingsSheets.kt`、`NotificationHealth.kt` | on/off/permission denied/channel blocked 状态；请求权限或跳系统设置；返回自动刷新；13 个测试 |
| 日常消息操作 | ✅ | `core/src/message_body.rs`、`ffi/src/lib.rs`、`Models.kt`、`SynaRepository.kt`、`ChatScreen.kt`、`GroupChatScreen.kt`、`Components.kt` | 加密 ReplyRef（key 8）；长按 Reply/Copy/Delete for me；仅本地删除并取消 pending outbox；Mark unread 只改本地最新 incoming，不回撤回执；1:1/群聊双端 E2E |
| 通知栏快捷回复 | ✅ | `SynaDeliveryService.kt`、`NotificationReplyReceiver.kt`、`NotificationReply.kt`、`AndroidManifest.xml` | Active-server 1:1/群聊 RemoteInput Reply；server/会话/长度校验；错误通知不含消息文本；8 个 JVM 测试 |
| Chats 过滤器 | ✅ | `Home.kt` | All / Unread / Groups；计数跟随过滤；归档入口保留 |
| 群组 burn-after-reading | ✅ | `SynaRepository.kt`、`GroupChatScreen.kt`、`Components.kt`、`SynaApp.kt` | MLS 群聊支持 8s/30s/2m；发送端 24h fallback；接收端仅在消息真正可见时启动计时；本地删除消息/附件缓存；UI 明示中继可能保留密文历史 |
| 群事件/成员哈希向量 | ✅ | `core/tests/group_event_vectors.rs` | create/add event canonical bytes、Ed25519 签名、event hash 输入、membership hash 链固定向量 |
| 签名 transcript 向量 | ✅ | `core/tests/transcript_vectors.rs` | auth/admission/deletion 的 canonical CBOR、domain-separated signing bytes 和 Ed25519 签名固定向量 |
| 协议已知答案向量 | ✅ | `core/tests/vectors.rs` | RFC 8032 Ed25519、RFC 7748 X25519、NIST AES-256-GCM、canonical CBOR、Syna ID、server ID/fingerprint 共 6 个固定向量 |
| Owner 封禁 API + Android UI | ✅ | `server/src/api.rs`、`store.rs`、`server/tests/bans.rs`、`SettingsSheets.kt`、`SynaRepository.kt` | 6 个服务端集成测试；owner list/create/unban；封禁后 auth/admission 返回 `403 banned` 并吊销 token；Android Bans 对话框已实测创建/列表/解除，数据库同步 |
| 服务端热备份 | ✅ | `server/src/backup.rs`、`main.rs`、`docs/backup.md` | `SYNA_BACKUP_DIR` 生成 SQLite `VACUUM INTO` 快照 + TLS/blobs/avatars + manifest；目录/文件 0700/0600；2 个单元测试 + 实机热备份验证 |
| MLS 握手 outbox | ✅ | `Models.kt`、`SynaRepository.kt` | commit/welcome 先持久化再发送；失败后轮询重试；server message_id 幂等去重；发送应用消息会等待未完成握手；E2E 覆盖建群/移除/自退 |
| UX 快速修复 | ✅ | `ChatScreen.kt`、`GroupChatScreen.kt`、`Home.kt`、`Onboarding.kt`、`SynaRepository.kt` | chat 内错误提示、密钥变更横幅、joining 状态、失败组重建、KeyPackage 缺包点名、联系人搜索、欢迎页滚动、被移除保留只读历史、group wake 事件；详见 `docs/reviews/2026-12-01-ux-review.md` |
| MLS 群组 | ✅ | `core/src/mls.rs`、`core/tests/mls.rs`、`ffi/src/lib.rs`、`server/src/api.rs`、`store.rs`、`SynaRepository.kt`、`SynaApi.kt`、`Models.kt` | OpenMLS 0.9.2；身份密钥 credential；KeyPackage 服务；group message log；50 人 smoke；Android 建群/加人/welcome/收发/移除/重加/自退提案；owner 按 signed membership 自动 reconcile MLS 成员；不可处理的 MLS 消息 3 次后跳过避免阻塞全组；E2E MlsTest 双端消息、移除、重加、自退 proposal + owner commit 已通过 |
| 三人群 E2E | ✅ | `GroupChatScreen.kt`、`SynaRepository.kt`、`server` 组路由 | A/B/C 三人群 `Trio`：创建、owner 不在线发现、群发 `HelloTrio`、C 退群、A 自动 repair、B 同步、A rename `TrioRenamed` 全部通过 |
| 群组本地清空 | ✅ | `GroupChatScreen.kt`、`SynaApp.kt` | Group Info 新增 Clear group history；删除本地 messages/cached attachments，不改变服务器成员关系 |
| 多服务器移除 | ✅ | `SynaRepository.kt`、`Home.kt`、`SynaApp.kt` | Servers sheet 每个非 active 服务器可 Remove；确认后移除本地 contacts/groups/messages/cached attachments，不删除服务器账号；active 服务器必须先切换 |
| 联系人密钥变更提示 | ✅ | `Models.kt`、`SynaRepository.kt`、`ChatScreen.kt` | 检测 signing key 变化、清除 verified、记录 `keyChangedAt`，Chat Info 显示警告；仍需用户线下比对 safety number |
| Admission nonce/签名 + 幂等重试 | ✅ | `core/src/admission.rs`、`ffi/src/lib.rs`、`server/src/api.rs`、`store.rs`、`server/tests/admission.rs`、`SynaApi.kt`、`SynaRepository.kt` | setup/invite 必须携带 nonce 与 Ed25519 `AdmissionTranscript`；绑定 server/mode/invite/bundle hash；nonce 单次消费；同一 identity + 原 bundle 的 signed retry 返回原 role，不重复注册/不重复用邀请；Android 对 409/网络失败自动换新 nonce 重试一次 |

## 复核发现 / 剩余待办

| 优先级 | 发现 | 状态 |
|---|---|---|
| 高 | `/v1/invites/redeem` 未认证、Argon2 在全局 DB mutex 内、code-only 扫描全部邀请 → CPU/DB DoS | ✅ 已修：候选查询后释放 DB 锁、spawn_blocking + semaphore(2)、code/bundle 上限、30/min 全局 + 按 invite 限流；仍有共享预算被攻击者耗尽的残余风险 |
| 中 | 退群状态由离群成员签名；若其随后 Reset 删除 bundle，其他客户端可能无法验证 leave；硬删除还允许旧 bundle 重注册同一 Syna ID | ✅ 已修：`deleted_identities` tombstone 阻止旧 bundle 重注册；group 响应下发 `event_actor_public`，客户端无需 bundle/contact 即可验证 leave（新 leave 已端到端验证） |
| 中 | Reset 的 204 响应丢失/进程死亡后，本地 token 仍在，重试 401；`store.wipe()` 静默忽略失败 | ✅ 已修：DELETE 始终携带 `syna_id`，tombstone 签名重试幂等；额外 401 时自动取新 nonce 无 bearer 重试；`store.wipe()` 校验失败并抛错；FatalScreen local-only wipe。进程死亡后仍需用户再次点 Reset。 |
| 低 | setup code 明文存内存、非常量时间比较、无 TTL/attempt/rate limit | ✅ Argon2 持久化、常量时间、TTL、attempt 锁定、提前短路、全局限流；raw code 仅进程内存与启动 stdout |
| 低 | 连点 Create invite 可能创建两个邀请，只显示第二个 code | ✅ 已加 in-flight guard，连点只创建一次 |
| 低 | 旧版本先退群再升级的 group 行没有 event/actor，客户端无法验证 member-signed state | 新 leave 已修复；旧行需 owner re-sign 或 event backfill；预发布开发库已清理 |
| 高 | Burn 计时可能在后台上台启动；`markRead` 对整段会话启动所有 burn；强制回执会带上非 burn 消息 | ✅ 仅可见消息启动；后台/信息页不启动；burn 回执只含 burn ID；E2E 验证后台不烧、打开后 8s 删除 |
| 中 | Burn 重试使用当前设置而非原消息设置；回执不排队；接收方时间戳未进入回执 | ✅ 重试沿用原 burn/TTL；轮询重试未确认回执；发送方以收到回执时开始计时并已写入协议文档；回执不含时间戳仍是已知偏差 |

## 本轮独立复核后补修

外部复核 subagent 确认了 4 个真实问题，均已修复：

1. `flushPendingSendsLocked` 会把“没有 outbox 条目的 FAILED 消息”误标为 SENT。现在只更新本次实际尝试过的 message ID。
2. 群发准备阶段某个成员失败时，只给成功成员建了 outbox，重试永远不会补发失败成员。现在改为 **all-or-nothing**：任一成员准备失败就不发送任何成员，整条消息标 FAILED；重试重新准备全部成员。
3. 添加新服务器时 `connectServer` 没有清空 `pendingSends`，会把旧服务器的 outbox 带进新服务器。现在新服务器状态以 `pendingSends = emptyList()` 开始，旧 outbox 保留在旧服务器快照中。
4. 预发送 `persistLocked()` 失败后，内存中的密文仍可能被 flush 发出。现在增加 `storeHealthy` 门闩：存储失败后停止 flush；只有一次成功保存把当前状态（含 outbox）真正落盘后才恢复发送。

另外补修（复核 Low 项）：

- 拉黑联系人 / 移除群成员时删除对应 pending outbox，避免已撤销的密文继续投递；flush 时再次校验 blocked / 群成员。
- `decrypt` 消费 skipped key 时显式 zeroize key/nonce。
- 服务端启动时删除旧的 43 字符明文 token 行；WAL/SHM 已存在时收紧为 0600。
- 会话初始化（init）仍保持“先发送、后持久化”：它不涉及链步复用（每次重新随机化 init），但崩溃会留下孤儿 init；列为后续低优先级。

## 后续 P1/P2

- 拆锁/流式附件与媒体缩略图缓存策略。
- group burn、ownership transfer、admin roles、Server GUI 原生邀请面。
- 更大的注册 transcript（多 OPK/token_hash）与 admission 幂等重试。
- 多客户端共享同一身份时的 token 轮换冲突（v1 明确单设备，暂不处理）。
- OS push、blob GC/备份面板、GUI 崩溃自动重启。

## 关键实现说明

### 1. S0 的落地方式

核心库新增了 `PendingEncryption`：

```rust
pub struct PendingEncryption {
    pub envelope: Envelope,
    pub next_state: Vec<u8>,
}
```

契约是 `prepare → persist(next_state) → send`，失败重发同一密文。当前 Android 尚未通过 FFI 调用该 API，而是在 `SynaRepository` 里用现有 `encrypt` 后立即 `upsertSessionLocked` + `persistLocked`，再调用 `sendEnvelope`，效果等价：

- 1:1：`sendPreparedBodyLocked` 在发送前持久化 `sessions` + `pendingSends`。
- 群发：为所有成员准备密文并持久化后，才开始网络发送；任一准备失败则整条不发送。
- 回执/输入状态/资料更新：加密后先持久化会话状态，再发送。
- 重试：`flushPendingSendsLocked` 重发 `PendingSend.envelope`，不重新加密。
- 崩溃恢复：`pollOnceLocked` 在认证后自动 flush 未确认的 outbox；服务端按 `(mailbox_id, envelope_id)` 幂等去重。

后续应把 FFI 暴露为 `prepareEncrypt*`，让类型系统强制这个顺序，而不是依赖调用方自觉。

### 2. 服务端常量（已对齐 `docs/server.md`）

| 常量 | 值 |
|---|---|
| Nonce TTL | 5 分钟 |
| Nonce 布局 | 8B 时间戳 + 8B 随机 + 16B HMAC-SHA256 |
| 重放缓存 | 8192 条，满则 503（不驱逐有效条目） |
| Envelope TTL | 30 天 |
| 单条 envelope | 1 MiB |
| 每身份队列 | 1 GiB / 100,000 条 |
| 发送速率 | burst 200，300/min |

### 3. Reset account（`DELETE /v1/identity`）

请求必须同时满足：

- `Authorization: Bearer <token>`；
- JSON body `{nonce, timestamp, signature, action: "delete"}`；
- 签名覆盖 `DeletionTranscript { server_id, syna_id, nonce, timestamp, action }`，域分隔 `delete-identity`；
- nonce 来自一次新的 `GET /v1/server`，5 分钟时间窗；签名验证通过后才消费 nonce。

服务端在同一个事务里删除 identity、tokens、mailbox/envelopes、opk_state、用户头像、拥有的 blobs、相关 grants 和防御性的 group_members；头像/blob 文件在提交后 best-effort 删除。前置条件：

- server owner → `409 owner_transfer_required`；
- 仍在任何群组 → `409 groups_pending`，消息列出群名；
- 其他成员 → `204`。

Android：

- `ResetDialog` 要求输入 `RESET`；设备设置了安全锁时再要求 Keyguard 凭据，没有安全锁时明确提示“typed confirmation is the only check”。
- 先调用服务端删除；离线、owner/group 前置失败都保留全部本地数据并在对话框中显示错误。
- 服务端成功后才清本地 keys、历史、媒体、壁纸、设置和所有本地 server profiles，回到 onboarding。
- README/UI 文案明确：只删除当前 active server 的服务器身份；其他 server profile 仅本地删除，服务器身份不删；已送达消息无法召回。

已验证：owner 和 group member 两条 409 路径都在两台模拟器上通过真实签名请求触发，并显示服务端错误；本地数据未删除。

协议偏差（M1 取舍，已记录）：

- 当前是硬删除，没有 `docs/protocol.md` 描述的 tombstone / 180 天 purge；由于 group 前置条件保证删除时没有活动群组，暂不需要 tombstone 维持群历史。
- 删除成功后 token 立即失效，因此不是严格幂等；客户端在收到成功响应后才清本地。若响应丢失，重试会得到 401，需要后续用 tombstone 或删除请求 ID 解决。
- owner 仍不能删除（没有 ownership transfer UI）；group member 必须等成员退群功能可用后才能删除。这是规范要求的安全前置，不是遗漏。

### 4. 多邀请/多成员

服务端：

- `POST /v1/invites`（owner bearer）：创建邀请，返回 `{invite_id, code, expires_at, max_uses, created_at}`；code 只显示一次。
- `GET /v1/invites`：列出状态 `active|expired|used|revoked`、uses/max。
- `DELETE /v1/invites/{id}`：撤销。
- `POST /v1/invites/redeem`：支持可选 `invite_id`（O(1)），否则扫描最多 20 个 active invites；Argon2id 校验在 DB 锁释放后通过 `spawn_blocking` + 并发 semaphore(2) 执行，再加锁原子递增 uses 并注册成员。
- 默认 7 天、`max_uses=1`，可配置到 100；旧 `invite_used` 进程级标志已移除；启动时不再打印邀请码。
- 兑换输入上限：code 64B、bundle 64KiB；全局 30/min、per-invite 30/min；Argon2 并发 2，队列等待超过 5s 返回 429 busy。
- 邀请码以 Argon2id（m=64 MiB, t=3, p=1）+ 16-byte salt 存储，原始 code 不落库。

Android：

- Server details → Invites（仅 owner）：创建、复制 code/link、查看 uses/expiry、撤销。
- 链接格式 `syna://setup?...&mode=invite&fp=...&i=<invite_id>`；`SetupLink` 解析 `i`，Onboarding/Add server 会把 `inviteId` 透传给 `connectServer`，服务端优先 O(1) 定位邀请。
- 已实测创建 `ckz6mjkatr`、列表 `Active · 0/1 used`、撤销后 `Revoked · 0/1 used`。

偏差：

- GUI 仍不管理邀请（避免持有 owner 凭据）；owner 在 Android 客户端创建。
- 旧文档写的 9 随机 + 1 checksum、`XXXXX-XXXXX` 展示格式未实现；当前是 10 位 Crockford（48 位随机），服务端接受带连字符/大写的展示形式。
- 文档把多用途邀请列为 v1.1；当前 `max_uses` 已支持 1..100。

### 5. 群成员退群

- Core：`GroupAction::Leave = 6`；`leave_group` / `leave_group_with_owner_doc` 生成 actor==target==self 的签名 leave event 和 successor state；epoch/revision 递增、membership hash 变化。普通成员可退；owner 仅在独自一人时可退，否则 `OwnerMustTransfer`。
- Server：`POST /v1/groups/{group_id}/leave`，bearer + `{state, event}`；校验 group/actor/target/action/previous_hash/epoch+1/revision+1，验证 event 与 successor state 的签名，事务更新 mirror；零成员时删除 group、member rows 和 group avatars。
- Android：Group Info → Leave group（owner 有多名成员时禁用并提示先移除成员）；确认后调用 FFI + server；本地 group 标记 `left=true`，保留历史，隐藏 composer 并显示“You left this group.”。
- 验证：B 在 `Test Group` 中退群，server mirror 从 2 人变 1 人（epoch 2/revision 4），B 本地只读；owner A 的 group 同步为 1 人。

偏差/边界：

- owner 没有 ownership transfer UI；owner 必须在移除其他成员后才能离开（或作为最后成员删除 group）。
- 退群后本地保留 group 记录和消息（`left=true`），但不再发送/接收；没有“删除本地群历史”按钮，可用 Clear chat 后续补。
- 退群后 group avatar 的本地缓存保留；server 只有零成员时删除 group avatar。
- 成员退群后 successor state 由退群成员签名；owner 客户端在同步时自动 `repair_owned_group_state` 重新签成 owner-signed state，随后 rename/add 正常；新成员若没有 owner 联系人，会按 state owner ID 拉取 bundle 自动补联系人并验证 group。

### 6. 已知边界

- `MAX_MESSAGES = 5000` 裁剪可能删除仍有 pending 的消息；`flushPendingSendsLocked` 会丢弃其 outbox 条目。后续应让裁剪跳过 pending 消息。
- `FLAG_SECURE` 目前是全局的，会阻止所有截图（包括二维码页面）；如产品不接受，可改为仅聊天页。
- Token 轮换会让升级后旧 token 立即失效；客户端会在一次 401 后重新认证。这是预期行为。
- 升级时旧明文 token 会被删除；同样触发一次重新认证。
- `PendingEncryption` 没有实现 `Drop` 自动 zeroize；调用方需显式清理 `next_state`（当前 Android 未使用该 API）。
- Padding 是破坏性升级：旧版本发出的未填充密文无法被新客户端解密；升级需客户端/服务端一起完成。最大桶 1 MiB 加上 envelope 头会超过服务端 1 MiB 上限，因此超大 payload 会被拒绝。

## 本地验证

```text
cargo test --workspace        # 487 tests, 0 failed
cargo clippy --workspace --all-targets -- -D warnings  # clean
cargo fmt --check             # clean
cd server-gui && ./gradlew test  # 98 tests, 0 failed
cd android && ./gradlew :app:connectedDebugAndroidTest  # 8 instrumentation tests, 0 failed
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug  # pass (433 JVM tests)
```

## 端到端验证（两台模拟器 + 两台中继）

本轮已实际执行并通过：

- 升级到新服务端后旧 token 返回 401，客户端自动重新认证；数据库中只剩 64 字符 SHA-256 token。
- 1:1 文本发送/接收（`OutboxTest1`、`AfterHardening`）。
- 群组文本发送/接收（`GroupOutbox1`、`GroupPostFix`），包括新成员校验和 all-or-nothing 准备。
- App force-stop/重启后消息与会话状态保持。
- 连续 300 次 `GET /v1/server` 后删除全部 token，客户端仍能重新认证并发送（`NonceFloodTest`）。
- 服务端 DB 与 WAL/SHM 权限为 0600；`envelopes.expires_at` 迁移列存在。
- Reset account：owner 触发真实签名 `DELETE /v1/identity` → `409 owner_transfer_required`；群成员 → `409 groups_pending` 并列出 `Test Group`；两者本地数据均保留。
- 多邀请：owner 在 Android Server details → Invites 创建邀请，界面显示 code/link；列表显示 `Active · 0/1 used`；撤销后显示 `Revoked · 0/1 used`。
- 群成员退群：B 在 `Test Group` 中 Leave，server mirror 变为 1 人（epoch 2/revision 4），B 本地历史保留且 composer 替换为 “You left this group.”。
- 群退群同步修复：A 创建 `LeaveTest`（A + 新 B，2 人），B 退群后 server 存储 leave event/actor；A 在下一轮 sync 通过事件+actor key 验证 successor state，界面从 2 人更新为 1 人。
- Owner 删除零成员群：A 作为最后成员 Leave and delete group，server group/member rows 变为 0，本地保留 `left=true` 的只读历史（0 members）。
- Owner re-sign / 新成员发现：B 加入后 A 创建 `RepairTest`（A+B），B 退群；A 自动把 member-signed state repair 成 owner-signed（server revision 2→3），随后 A 成功把群改名为 `Repaired`（revision 4，event actor A）。
- Padding：升级后 A 发送 `PaddedHello` 给 B，1:1 消息正常加密/解密（ciphertext 走 512B 桶）。
- Burn-after-reading：A 在 Chat Info 选择 8 秒 burn，发送 `BurnTest`/`Burn2`；B 打开后双方约 8 秒删除；B 的日志确认 `expired=1`。
- Burn 可见性修复：B 停在 Chats 列表时 A 发送 `BurnBg`/`BurnVis`，10 秒后消息仍在；B 打开会话后才开始 8 秒计时并双端删除。
- 附件本地加密：A 发送 `syna-test.png`，A/B 的 `files/attachments` 均为 `.enc`，B 按需解密到 `cache/syna-open` 后正常显示；带 burn 的图片在到期后连同 `.enc`/缓存一起删除；升级后启动时旧的 2 个明文附件自动迁移为 `.enc`；B 打开图片时 `cache/syna-open` 出现解密副本，返回 Chats 后缓存被清空。
- Setup code 持久化：新建未 claimed 服务器启动打印 `Setup code: ...`，DB 仅有 16B salt、32B Argon2 hash、13B ASCII created_at，无 raw code。
- 搜索定位：A 搜索 `PaddedHello` 出现 MESSAGES 结果，点击后直接打开 Ren3 会话并定位到该消息。
- Admission 签名：A 用 setup code（`4n4wgw5yw4`）签 `AdmissionTranscript` 成为 9455 服务器 owner；A 创建邀请 `63wszy1g10`，B 用同一身份签名兑换成功，server 9455 identities = owner + member，invite uses=1/1。
- 多服务器：A 的 Manage servers 同时存在 `Home Relay`（9443）、`Syna`（9444）、新 `Syna · active`（9455）；切换回 Home Relay 后 Ren3 会话与历史仍在；A 在 9443 发送 `AfterAdmission`，B 从 9455 切回 9443 后收到。
- 群组清空：A 在 `Repaired` 发送 `ClearMe`，Group Info → Clear group history 确认后消息消失，群仍在（1 member），server 成员关系未变。
- MLS：A 创建 `MlsTest` 并加 B，B 自动 join Welcome；A/B `MlsHello`/`MlsReply` 双向成功；A 移除 B 后 B 群消失且新消息不可见；A 重新加 B 后再次收到消息；B 自发 self-remove proposal，A 自动 commit，server MLS epoch 12 且成员只剩 A。
- 三人群：A 创建 `Trio`（A owner + B Ren3 + C Kai），C 在无 A 联系人的情况下自动发现群并收到 `HelloTrio`；C 退群后 server 变 2 人，A 自动 repair，A rename 为 `TrioRenamed` 成功。
- 移除服务器：A 在 Servers sheet 移除非 active 的 9444 `Syna`，列表仅剩 Home Relay 与 9455，active 服务器 Remove 按钮禁用。
- Reset 成功路径：B 退群后在 Profile → Reset account 输入 RESET；server 删除 B 的 identity/mailbox/tokens，Android 回到 onboarding。A 的 owner Reset 仍被 `409 owner_transfer_required` 阻止。
- Tombstone/幂等 Reset：B 的新身份再次 Reset，server 删除后写入 `deleted_identities`（32B signing key），Android 再次回到 onboarding；旧 bundle 重注册由服务端测试拒绝。
- 多邀请 + 首用确认：B 创建新身份 `Ren2`，输入 A 新建的 invite code，勾选 trust-on-first-use 后成功加入；server identities 变为 owner + 新 member，invite uses=1；A 添加 `syna:5st92-...` 并发送 `WelcomeRen2`，B 收到。
- Owner 封禁：A 在 Server details → Bans 输入测试 Syna ID 与 reason；列表显示 humanized ID、reason、时间；`bans` 表出现对应行；点 Unban 后列表恢复 “No banned identities.” 且 DB 行删除。
- 封禁真实成员：A 封禁 B 的 `syna:3mkqf-...` 后，B 的 token 行被删除（count=0），B 界面变为 `Offline`，logcat 持续出现 `ApiException: identity is banned`；A 点 Unban 后 `bans` 表清空，B 自动恢复 `Member · connected`。封禁后的 auth/admission 拒绝另有 6 个服务端集成测试覆盖。
- 资料更新持久重试：关闭 9443 中继后 A 将名字改为 `Mei Queue`，界面显示 `Offline`；重启中继后 A 自动恢复 `Owner · connected`，B 收到新名字；改回 `Mei Chen` 后 B 同步恢复。
- 群组 burn-after-reading：A 创建 `BurnTestGroup`（A+B）并设置 8 秒 burn；A 发送 `GroupBurnTest`/`BurnProbe2`/`BurnObserve`，B 打开群后消息可见并在约 8 秒后从本地消失（Home 预览也消失），A 仍保留发送副本用于 24h fallback；服务端 group log 仍为密文行 3/4/5。随后把 burn 设为 Off 并发送 `NormalGroupMsg`，B 打开 12 秒后消息仍在，确认非 burn 路径无回归。
- 通知分组：B 退到后台后收到 A 的 `NotifyA`/`NotifyB`；`dumpsys notification` 显示 child（id 425685）与 summary（id 1569141）共享 `groupKey=syna-messages-0cd3e355`，summary 标题 `Home Relay`、child 标题 `Mei Chen`、`number=4`，两者均为 `pkg=com.syna.app`。
- 服务器 owner 移交：A 在 Server details 输入 B 的 Syna ID + `TRANSFER`；DB owner 从 A 变为 B，A 显示 `Connected · Member` 且 owner 按钮消失；B 在 30 秒内自动变为 `Connected · Owner`，Bans 对话框可正常打开；B 再转回 A，A 自动恢复 owner，B 回到 member。
- 群组图片 burn：A 在 `BurnTestGroup` 设置 8 秒 burn 并发送 `syna-test.png`；B 打开群后图片可见（`content-desc="syna-test.png"`），约 8-11 秒后从 B 的界面消失，A 仍保留两张发送副本。
- 回复引用：A 长按 B 的 `ReplyBase` 选择 Reply，发送 `QuotedReply2`；B 的 1:1 气泡显示 `ReplyBase` 引用条和正文。A 在 `BurnTestGroup` 回复 `NormalGroupMsg` 并发送 `GroupQuote`，B 群聊气泡显示发送者名+引用预览。
- 仅本地删除/标记未读：A 长按 incoming `UnreadProbe` 选择 Delete for me 并确认，提示 “Message deleted for you.” 且该行从 A 本地消失；A 在 Ren3 菜单选择 Mark unread，Home 显示未读角标 1。
- Chats 过滤：All / Unread / Groups 三个 chip 可用；Unread 只保留有未读的会话，计数同步变化。
- 草稿/转发：A 在 Ren3 输入 `DraftHello` 后返回，Home 显示 `Draft: DraftHello`，重进聊天草稿恢复；发送后草稿清空。长按 `DraftHello` 选择 Forward → `BurnTestGroup`，提示 “Forwarded to BurnTestGroup.”，B 在群聊收到 `DraftHello`。
- 图片查看器：A 从 Group Info 的媒体区打开 `syna-test.png`，进入应用内查看器，显示文件名与 `Close photo`/`Share photo`/`Save photo`。
- 通知动作：B 后台收到 A 的 `ActionProbe` 后，`dumpsys notification` 显示 child（id=425685）`actions=3`（Reply/Mark read/Archive），并属于 `syna-messages-0cd3e355` 分组；动作策略另有 8 个 JVM 测试。
- 热备份 fail-closed：对运行中的 9443 执行 `SYNA_BACKUP_DIR=/tmp/syna-backup-e2e SYNA_TLS=1 ...`，输出 `TLS included: true`；`backup.json` 的 `database_sha256` 与 `syna.db` 实际 SHA-256 一致，TLS `key.pem`/`cert.pem` 均为 0600。
- SQLite v3 增量消息：修复消息行 AAD 误用数据库 schema version 的回归后，非过期消息写入、强停、重启后仍保留；`Clear chat` 后 live 与 snapshot 同步删除，未复活。

未做：真实断网下的 outbox 自动重发（受 UI 自动化限制，代码路径与单元测试覆盖）。
