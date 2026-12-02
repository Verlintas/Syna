# Syna v1 独立审计（2026-11-30）

> 状态：只读审查记录。审查期间未修改任何生产代码，未提交。
> 基线：`8d71bce227f04b92cd74672005902c81f947921f`（Initial commit）+ 当前全部未提交工作树。
> 后续如代码行号变化，以本目录记录的代码片段和符号名为准，行号仅作定位参考。

## 目录

| 文件 | 内容 |
| --- | --- |
| [functional-gaps.md](functional-gaps.md) | 功能缺失审查原始报告（subagent A，未编辑） |
| [security.md](security.md) | 安全审查原始报告（subagent B，未编辑） |
| [tests-architecture.md](tests-architecture.md) | 测试/架构/可靠性审查原始报告（subagent C，未编辑） |
| [verification.md](verification.md) | 主代理对关键结论的逐条代码抽查记录 |
| [../2026-11-30-design-review.md](../2026-11-30-design-review.md) | 外部设计评审原文（用户提供，注明由 Anthropic Claude Opus 5.5 编写；未编辑） |
| [design-review-verification.md](design-review-verification.md) | 主代理对外部设计评审的逐条复核、事实修正与增量分析 |
| [p0-progress.md](p0-progress.md) | P0 修复的实际落地状态、关键实现说明、已知边界与验证记录 |
| [consolidated.md](consolidated.md) | 合并去重后的结论与优先级计划（主代理） |

## 审查方法

三个独立 subagent 并行执行，另有一份用户提供的外部设计评审；均为只读：

1. **功能**：从 `README.md`、`docs/m1-status.md`、`docs/00-decisions.md`、`docs/roadmap.md`、`docs/protocol.md` 出发，沿 Android UI → `SynaRepository` → REST/FFI → server 路由逐条验证文档声明的功能是否真的接通，并排除文档明确标注为概念阶段/后续版本的内容。
2. **安全**：按威胁模型对抗性审查认证/授权/IDOR、密码学正确性、输入校验与 DoS、TLS/固定、客户端存储、FFI 边界、Server GUI 进程模型。
3. **测试/架构**：映射测试覆盖，审查错误处理、事务边界、SQLite 并发/迁移、Android 协程竞态、持久化、通知路由、进程监督，并给出 2–3 周工程计划。
4. **外部设计评审**：用户提供的独立报告（注明由 Anthropic Claude Opus 5.5 编写），聚焦协议/架构方向性问题；主代理对其逐条复核，结果见 `design-review-verification.md`。

主代理随后对全部 P0/P1 结论做了独立代码抽查（见 `verification.md`），并修正了少量严重度判断：

- Android 首次 HTTPS 使用 TOFU 是**已文档化的设计**（`docs/deployment.md:116-117`，`docs/transport.md:3`），不算漏洞；真正的缺陷是 **release 构建仍允许明文 HTTP**（`docs/transport.md:164-166` 只允许开发构建）。
- `docs/m1-status.md` 已把「索引加密数据库 + 迁移」「OPK 池」「全服务器同时事件流」「客户端删除服务器」「通知分组」列为 v1 前待办，因此在功能审查中归为**已知后续范围**，不与新发现的缺陷混为一谈。

## 结论摘要

### 最阻塞的功能缺失

1. 一个服务器只能接纳 1 名成员（邀请码一次性、无轮换），三人以上群组不可用。
2. Reset account 不删除服务器身份，owner 会永久孤立自己的服务器。
3. 成员无法退出群组。
4. Burn-after-reading 未实现，只有发送即计时的 TTL。
5. 已读回执/输入状态强制开启，违反「默认关闭」的隐私决策。
6. 资料更新后会重复发放同一个 OPK，违反协议「MUST NOT return an OPK twice」。

### 最高风险的安全问题

1. **发送管道非原子导致 AES-GCM nonce 复用**：`encrypt → send → persist` 在进程死亡、群发部分失败或切换服务器后可能从旧链状态重新加密（S0）。
2. `core/src/session.rs` 的 ratchet 在 AEAD 验证前改写会话状态：伪造/重放一个包即可永久破坏会话（DoS + 消息丢失）。
3. `/v1/server` 的全局 nonce 池可被任意人刷满，导致全服务器登录失败。
4. 邮箱无配额/TTL/发送限速，任意注册成员可无限写盘。
5. Bearer token 明文落库、无吊销，与协议「stored hashed」矛盾。
6. 群消息不校验发送者是否为当前成员（block 只作用于 1:1，群消息不受影响是文档化行为）。
7. FFI 把长期身份种子导出给 Kotlin，违反威胁模型。

### 建议的修复顺序

**P0（真实部署前）**

> 状态（2026-12-01）：P0 全部完成；并完成通知路由、CBOR 严格 canonical、媒体索引、跨 ratchet 乱序、tombstone/幂等 Reset、邀请兑换 DoS 加固、TOFU 首用确认、回执/typing 默认关闭、owner re-sign、协议 padding、last-good 状态备份、Burn-after-reading、附件本地 at-rest 加密、setup-code Argon2 持久化、admission nonce/签名。并已把新群组切换到 MLS（OpenMLS 0.9.2，50+ 目标，单份群消息日志、KeyPackage、移除/自退）。剩余主要是旧 pairwise 群迁移、群组 burn、MLS 管理的 owner/admin 策略、拆锁/流式附件、Server GUI 邀请面和更大的注册 transcript。详见 [p0-progress.md](p0-progress.md)。

1. 发送原子化 + outbox + `PendingCiphertext`（`core/src/session.rs`、`SynaRepository.kt`）。
2. Ratchet 事务化（`core/src/session.rs`）。
3. 群发送者成员校验（`SynaRepository.kt`，可选服务端镜像校验）。
4. 多邀请/成员模型（`server/src/api.rs`、`store.rs`、Server GUI）。
5. `DELETE /v1/identity` + Reset 流程（`api.rs`、`SynaRepository.resetAccount`、`Home.kt`）。
6. Token 哈希化 + 吊销 + DB 权限（`store.rs`、`api.rs`）。
7. 认证抗 DoS：替换全局 nonce 池 + 限流。
8. 信封配额/TTL/大小上限（`store.rs`、`api.rs`）。
9. Android release 禁明文 + TOFU 阻断提示（`AndroidManifest.xml`、`SynaApi.kt`）。

**P1（v1 完整性）**

10. 填充（发布前协议决策）。
11. 跨 ratchet 乱序 + `used_ratchet_pubs`。
12. CBOR 严格 canonical 解码。
13. 附件本地二次加密。
14. Burn-after-reading。
15. 回执/输入状态默认关闭、可开启。
16. 成员退群。
17. OPK 只在真正变化时重置。
18. 通知路由去重/分组。
19. 持久化迁移链 + last-good 备份 + 失败即 FATAL。
20. Chat Info 媒体索引 + 搜索消息锚点。
21. 联系人密钥 TOFU pinning / 变更提示。

**P2（质量与方向性）**

22. GUI 崩溃自动重启、就绪探针、优雅关闭。
23. 服务端结构化错误日志 + request ID；连接池、ALPN/HTTP2、定时 GC。
24. FFI 错误路径/并发测试；CBOR/envelope/group fuzz。
25. 头像 ETag/304、`FLAG_SECURE`、Chat Info Server 卡片跳转。
26. 身份模型演进、`GroupCipher`/MLS 评估、PQ 抽象。
27. 全局 5000 条消息上限的归档/导出策略。

完整依据与文件级修复建议见 [consolidated.md](consolidated.md)，原始报告保留在三个子文件中；外部设计评审的确认项与事实修正见 [design-review-verification.md](design-review-verification.md)。落地状态、常量与端到端验证见 [p0-progress.md](p0-progress.md)。
