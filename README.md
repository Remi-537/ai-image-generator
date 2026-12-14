# 帘景

Android 客户端用于窗帘效果图生成和编辑。Vue 管理端用于开通员工账号、停用账号和重置密码。两端共用 Spring Boot 后端。

## 启动后端

1. 准备 MySQL 数据库 `curtain_studio`，给应用使用的数据库连接账号授权。参照 [环境变量示例](ai-image-generator-backend/.env.example) 设置 `CURTAIN_DB_URL`、`CURTAIN_DB_USER` 和 `CURTAIN_DB_PASSWORD`，并设置 `DASHSCOPE_API_KEY`。`CURTAIN_STORAGE` 指向需要保留的图片目录。将这些环境变量加载到运行后端的进程。
2. 在 `ai-image-generator-backend` 运行 `mvn verify`。然后在交互式终端执行下方命令，按提示输入首位管理员的账号和密码。员工和管理员的密码均以 BCrypt 摘要存入数据库。
3. 启动服务。开发配置使用端口 `8080`，生产配置使用端口 `18088`。任务执行使用单个后端实例，数据库和图片目录需要一起保留。

```powershell
java -jar target/ai-image-generator-backend-0.0.1-SNAPSHOT.jar --init-admin
java -jar target/ai-image-generator-backend-0.0.1-SNAPSHOT.jar
```

## 管理端

在 `ai-image-generator-front` 执行 `npm ci` 和 `npm run dev`。使用管理员账号登录后开通员工账号。部署时运行 `npm run build`，通过同一站点提供 `dist` 静态文件，并将 `/api` 转发到后端。

## Android

在 `ai-image-generator-app` 使用 Android Studio 或执行 `./gradlew.bat :app:assembleDebug`。默认地址 `http://10.0.2.2:8080` 指向本机模拟器对应的后端。真机或部署环境可通过 Gradle 参数 `-PcurtainApiUrl=https://你的服务域名` 指定接口。调试构建允许 HTTP，发布构建使用 HTTPS。Android 17 连接局域网地址时需要授予系统的本地网络权限。
