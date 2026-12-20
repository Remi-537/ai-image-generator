# 帘景

Android 与网页版共用 Spring Boot 后端。网页版提供窗帘试装台和 AI 对话，管理员还可以查询、新建、编辑、删除员工，停用账号、重置密码或让员工设备下线。

## 启动后端

1. 准备 MySQL 数据库 `curtain_studio`，给应用使用的数据库连接账号授权。设置 `CURTAIN_DB_URL`、`CURTAIN_DB_USER` 和 `CURTAIN_DB_PASSWORD`。窗帘工具需要 `DASHSCOPE_API_KEY`，AI 对话需要 `DEEPSEEK_API_KEY`。`CURTAIN_STORAGE` 指向需要保留的图片与附件目录。将这些环境变量加载到运行后端的进程。 [环境变量示例](ai-image-generator-backend/.env.example)
2. 在 `ai-image-generator-backend` 运行 `mvn verify`。然后在交互式终端执行下方命令，按提示输入首位管理员的账号和密码。员工和管理员的密码均以 BCrypt 摘要存入数据库。
3. 启动服务。开发配置使用端口 `8080`，生产配置使用端口 `18088`。任务执行使用单个后端实例，数据库和图片目录需要一起保留。

```powershell
java -jar target/ai-image-generator-backend-0.0.1-SNAPSHOT.jar --init-admin
java -jar target/ai-image-generator-backend-0.0.1-SNAPSHOT.jar
```

## 网页版

在 `ai-image-generator-front` 执行 `pnpm install` 和 `pnpm dev`。员工登录后可进入工具页，管理员可在员工管理中开通账号。部署时运行 `pnpm build`，通过同一站点提供 `dist` 静态文件，并将 `/api` 转发到后端。网页登录后的语音录制使用 HTTPS 或 localhost。

网页版参考 chat-demo v0.1.4（MIT）的会话侧栏、消息区域和输入栏。页面由 Vue 实现，员工登录和工具数据走帘景后端。 [chat-demo](https://github.com/deepseek-ai/chat-demo/tree/cdf9617)

## 登录与踢下线

Spring Boot 4 使用 Sa-Token 1.46.0。登录时 `StpUtil.login(id)` 通过 `Set-Cookie` 设置 `satoken`，响应体只返回员工资料。浏览器发出同源请求时自动携带 Cookie。Android 读取同一个响应 Cookie，后续在 `Cookie` 请求头中携带。使用 HTTPS 部署时设置 `CURTAIN_COOKIE_SECURE=true`。 [Sa-Token 登录认证](https://sa-token.cc/start/example.html)

会话使用 Sa-Token 默认的单实例内存存储。升级后首次访问和服务重启后需要重新登录。已有 `employee_sessions` 表保留。员工密码、方案和对话历史继续由 MySQL 保存。 [Sa-Token 存储接口](https://sa-token.cc/api/sa-token-dao.html)

管理员通过 `POST /api/employees/{id}/kickout` 使用 Sa-Token 的 [踢人下线](https://sa-token.cc/use/kick.html)，目标员工的各设备在下一次鉴权时退出登录，账号可以再次登录。停用、删除或重置密码也会撤销已有会话。

## Android

在 `ai-image-generator-app` 使用 Android Studio 或执行 `./gradlew.bat :app:assembleDebug`。默认地址 `http://10.0.2.2:8080` 指向本机模拟器对应的后端。真机或部署环境可通过 Gradle 参数 `-PcurtainApiUrl=https://你的服务域名` 指定接口。调试构建允许 HTTP，发布构建使用 HTTPS。Android 17 连接局域网地址时需要授予系统的本地网络权限。
