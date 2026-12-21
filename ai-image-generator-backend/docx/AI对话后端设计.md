# 帘景 AI 对话后端设计

## 回答与输入交互

参考 [chat-demo v0.1.4](https://github.com/deepseek-ai/chat-demo/tree/cdf9617)（MIT）的消息渲染、附件任务、录音与滚动行为。客户端沿用帘景员工会话和图片任务，结构化回复、链接阅读与语音通过共享后端接入 DeepSeek。

网页使用 Markdown、KaTeX 和 Mermaid 渲染正文。Android 使用 Markwon 原生排版和 JLaTeXMath 公式渲染，Mermaid 资源随安装包分发。两个客户端通过 SSE 接收正文、思考和联网步骤，回复结束后可朗读或重新生成。

普通提问的分支记录父消息和父回复，历史数据首次产生分支时按原顺序补齐。切换提问和回答版本后，客户端尽量保持该轮消息在视口中的位置。续写给当前结束的回复创建新版本，旧回复仍可查看。DeepSeek 的前缀续写只支持未调用联网工具的被截断或停止的回复。 [联网工具与续写](https://api-docs.deepseek.com/zh-cn/guides/web_tools/)

Android 使用原生页面，移动端布局、控件和图标参考 DeepSeek 官方 [chat-demo v0.1.4](https://github.com/deepseek-ai/chat-demo/tree/cdf9617)。对话入口属于工具页。员工登录后，在对话侧栏查看自己的会话历史。窗帘试装的图片、生成任务和历史继续使用现有接口。

后端已提供下列接口。启动时通过 `DEEPSEEK_API_KEY` 配置服务密钥，`DEEPSEEK_BASE_URL` 默认指向 `https://api.deepseek.com`。现有 MySQL 初始化会创建聊天表。后端只返回应用自己的附件 ID，DeepSeek 文件 ID 保存在服务端。

## 实现前调研

| 参考方案 | 采用的部分 | 实现取舍 |
| --- | --- | --- |
| [DeepSeek chat-demo](https://github.com/deepseek-ai/chat-demo/tree/cdf9617)，MIT，2026-11-24 更新，官方开源示例 | 移动端会话布局、附件与语音草稿流程 | 将示例的直连与浏览器本地存储替换为公司后端代理和员工维度的数据库存储，原生端沿用现有登录凭证 |
| [DeepSeek 官方 API](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion) | `deepseek-flash`、OpenAI 兼容的 Chat Completions 与 Files、流式响应和工具调用 | 聊天、图片和文档走 DeepSeek 的 OpenAI 兼容协议。语音沿用官方示例的 ASR 和 TTS 接口。客户端使用公司服务定义的消息格式 |

聊天流式回答优先采用 SSE，客户端展示增量，返回应用后以服务端快照恢复。仅轮询可以复用窗帘任务的模式，但短轮询会使回答成批跳出，间隔太短又会增加请求。WebSocket 适合持续双向会话，本工具只需要上传后接收回答，首版采用 REST 与 SSE 即可。

### 对话图片生成

[chat-demo v0.1.4](https://github.com/deepseek-ai/chat-demo/tree/cdf9617)（MIT）提供已上线的会话历史、附件和输入栏交互。保留现有 Vue 输入栏，参考[豆包网页版](https://www.doubao.com/chat/)的独立图片生成入口。图片链路沿用本项目的后台任务、千问和本地图片存储，原生会话继续使用已有界面。

图片消息关联原提示词、本次改写、参考素材及任务。发送新指令时可引用本会话已完成的图片。编辑旧提示词时从旧请求复制参考素材与底图，在原轮次创建一个新版本，旧版本和后续消息可以继续查看。退出页面后任务继续，任务进度通过同一会话的图片接口查询。

## 后端分层

- `ChatController` 接收 REST、multipart 和 SSE 请求。调用现有 `EmployeeService.authenticate(authorization)` 获取员工 ID，沿用登录、停用和改密机制。
- `ChatService` 定义会话、草稿附件、回复、语音转文字的业务方法。 `service.impl.ChatServiceImpl` 校验归属、维护回复状态并调度生成。上游 HTTP 请求与数据库事务分开执行。
- `ChatMapper` 使用 MyBatis 保存会话、消息、回复版本和文件归属。按员工 ID 和记录 ID 查询、更新、删除。跨员工的会话、附件和回复统一按不存在返回。
- `DeepSeekChatClient` 封装 Chat Completions、Files 和 ASR。服务端从环境变量读取 DeepSeek API Key。使用 SLF4J `@Slf4j` 记录请求 ID、回复 ID、上游状态、耗时和用量。聊天正文、音频、附件内容、令牌及密钥不写入日志。

## REST 与流式响应

应用接口使用 Sa-Token 的员工登录 Cookie。浏览器同源请求、Android 请求及 SSE 建连均使用 `satoken`。后台发送流式更新前验证建立该连接的会话。列表按 `updatedAt`、`id` 倒序做游标分页。路径中的 ID 均由本服务生成。

| 方法和路径 | 契约 |
| --- | --- |
| `GET /api/chat/conversations?cursor=&limit=` | 返回会话标题、更新时间、最近回复状态和下一页游标 |
| `POST /api/chat/conversations` | 新建会话，可选标题 |
| `PATCH /api/chat/conversations/{id}` | 更新会话标题 |
| `DELETE /api/chat/conversations/{id}` | 删除会话及其附件访问权限，取消同一会话中正在生成的回复 |
| `GET /api/chat/conversations/{id}/messages?before=&limit=` | 读取消息、当前回复版本、附件信息及最近保存的回复正文，供再次进入时恢复 |
| `POST /api/chat/attachments` | 上传图片或文档，返回本地 `attachmentId`、文件名、类型、大小、上传处理状态和图片缩略图入口 |
| `GET /api/chat/attachments/{id}` | 查询上传处理状态和失败原因 |
| `GET /api/chat/attachments/{id}/content?variant=thumbnail` | 获取图片缩略图。原图和文档通过 `variant=original` 按需下载 |
| `POST /api/chat/conversations/{id}/messages` | 提交 `clientRequestId`、`text`、`attachmentIds`、`thinking`、`search`，返回 `messageId`、`replyId` 和初始状态 |
| `POST /api/chat/messages/{id}/replies` | 对同一条提问生成一个新的回复版本，保留此前版本 |
| `GET /api/chat/replies/{id}/events` | SSE。首帧返回当前快照，后续返回正文增量、来源与状态 |
| `POST /api/chat/replies/{id}/stop` | 停止生成，尝试关闭上游流，保留已收到的正文 |
| `POST /api/chat/voice/transcriptions` | 语音转文字，返回 `text`。客户端把结果填入可编辑草稿，员工确认后再发送 |

SSE 事件为 `snapshot`、`delta`、`sources`、`state`。事件 ID 对应递增的 `revision`，`delta.text` 追加正文，其他三种事件的 `text` 替换当前正文。重连先取快照，再接续大于快照版本的增量。读取历史和收取事件均校验回复归属。关闭 App、退出当前页或 SSE 断线只解除订阅，服务端继续生成。

回复状态为 `QUEUED → RUNNING → SUCCEEDED / FAILED / STOPPED / INTERRUPTED`。用 `employeeId + clientRequestId` 保证同一次发送或重新生成幂等。同一 ID 对应相同提交时返回原回复，提交内容变更时返回 409。提交时在同一短事务内写入问题、附件关系和待生成回复。每个会话同一时刻只运行一条回复。服务端按阶段保存全文和状态，生成超过 6 分钟没有更新时恢复任务为 `INTERRUPTED`，用户可用新请求 ID 重试。状态更新采用条件更新，主动停止后丢弃迟到事件。

## MySQL 数据模型

| 表 | 主要列和约束 |
| --- | --- |
| `chat_conversations` | `id, employee_id, title, created_at, updated_at`。索引 `(employee_id, updated_at, id)` |
| `chat_messages` | `id, conversation_id, employee_id, sequence, text, active_reply_id, created_at`。每个会话的 `sequence` 唯一 |
| `chat_replies` | `id, message_id, conversation_id, employee_id, version_no, client_request_id, thinking, search_enabled, status, answer, provider_blocks, revision, error_code, created_at, updated_at`。唯一键 `(employee_id, client_request_id)` 和 `(message_id, version_no)`。索引 `(status, updated_at, id)`。来源保存在 `provider_blocks.annotations` |
| `chat_attachments` | `id, employee_id, original_name, media_type, byte_size, thumbnail, provider_file_id, provider_expires_at, created_at`。原文件和缩略图使用员工 ID 与附件 ID 定位 |
| `chat_message_attachments` | `message_id, attachment_id, position`。保存附件顺序 |

MySQL 保存元数据，文件放在 `CURTAIN_STORAGE/chat`。客户端提交附件 ID，发送时校验归属和就绪状态。上传成功后返回 `READY`。图片支持 JPEG、PNG、GIF，返回缩略图和鉴权下载地址。文档支持 PDF、Word、PPT、Excel、TXT、Markdown、CSV 和 JSON。单份图片或版面解析文档最大 64 MiB，文本或表格最大 32 MiB，每条消息最多添加 8 个不同的附件。后台清理超过 24 小时且未关联消息的附件，绑定到会话的附件随会话保留。删除失去引用的附件时，服务端一并请求清理上游文件。

## DeepSeek 适配

服务地址为 `https://api.deepseek.com`，请求头使用 `Authorization: Bearer <DeepSeek API Key>`。

- 聊天使用 `POST /chat/completions`，模型为 `deepseek-flash`，设置 `stream: true`。正文读取 `choices[].delta.content`。深度思考使用 `thinking.type: enabled` 和 `reasoning_effort: high`。收到实际推理片段后，应用接口以 `reasoningReceived` 更新界面状态。携带工具的多轮请求按 DeepSeek 文档回传历史 `reasoning_content`，上游所需原始字段保存在 `provider_blocks`。
- 智能搜索在请求的 `tools` 中声明 DeepSeek 扩展 `deepseek_web_search`。从流式末尾的 `server_tool_calls` 提取实际来源，有后续提问时按官方要求原样回传对应字段。正式接入前使用公司的 API 账号验证能力、流式字段和用量。
- 文件使用 `POST /files`。通过 `multipart/form-data` 上传，`purpose` 放在 `file` 前。图片、普通文本和表格使用 `user_data`，PDF、Word、PPT 使用 `rich_layout_recognition`。收到 DeepSeek 的 `file_id` 后，在聊天消息的 `content` 中添加 `{"type":"file","file_id":"file-api-…"}`。上游文件有效期为 30 天，继续引用过期文件时从本地补传。此链路只用 Bearer 鉴权。
- ASR 使用 `POST /v1/tools/asr`。首版编码采用 16-bit PCM 单声道 WAV，示例限制为 120 秒、8 MiB。响应只用于转写草稿，录音处理完成后清理临时文件。

附件超限返回 413，类型不支持返回 415。错误响应沿用 `message` 并增加机器可读 `code`。余额不足、限流、上游超时和无效附件分开映射，生成失败后的重试使用原提问和新回复版本。

## 联调验收

1. 使用两个员工验证会话、文件、生成流和删除操作隔离。同一员工换设备能读取同一会话。
2. 同一请求提交两次只触发一次实际生成。断开客户端后任务继续，重连时无重复正文或状态回退。
3. 测试附件上传、图文消息、附件跨账号引用失败、缩略图访问和原文件下载。
4. 验证思考、搜索和来源事件。验证语音只回填草稿。停止后保留已收到的正文，重新生成后可查看旧版本。

官方参考

- [聊天补全](https://api-docs.deepseek.com/zh-cn/api/create-chat-completion)
- [视觉理解](https://api-docs.deepseek.com/zh-cn/guides/vision)
- [Files API](https://api-docs.deepseek.com/zh-cn/guides/files_api)
- [思考模式](https://api-docs.deepseek.com/zh-cn/guides/thinking_mode)
- [联网工具](https://api-docs.deepseek.com/zh-cn/guides/web_tools/#chat-completions-api)
- [官方示例的语音接口](https://github.com/deepseek-ai/chat-demo/blob/cdf9617/src/services/api/speech.ts)
