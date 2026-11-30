# MobWriter 私密同步服务

Android 自动连接 MobWriter 账号服务。首次注册成功后，用户回到登录页，输入密码登录。登录后可以新建草稿，也可以从系统文件选择器导入 UTF-8 Markdown 原稿。文稿保存在账号自己的空间。应用保存原始 Markdown 字符，包括 front matter、代码围栏和换行。此接口只同步文本，引用的本地图片需要单独传输。

## 运行

在本目录构建镜像。把回环端口接入自己的 HTTPS 反向代理，给数据目录使用持久卷。

```sh
docker build -t mobwriter-sync .
docker run -d --name mobwriter-sync --restart unless-stopped \
  -p 127.0.0.1:8000:8000 -v mobwriter-data:/app/data mobwriter-sync
```

服务使用 SQLite。可通过 SQLite 在线备份接口备份数据库。数据库存有私密原稿，应限制访问。密码使用 scrypt 散列，设备会话使用随机令牌，数据库保存其摘要。会话有效期为 30 天。退出只注销当前会话。

官方客户端首次认证时从项目 v0.2.0 Release 的 `account-service.json` 读取公开的 `accountService` HTTPS 地址。发布维护者管理这个附件，仅放公开服务入口。已登录设备沿用保存的账号连接。

## 托管账号

注册和同步可以独立使用。在要开放托管授权时，从 [配置模板](../config/sync-service.example.env) 复制一份到忽略的 `config/sync-service.local.env`，通过容器的 `--env-file` 或 systemd 的 `EnvironmentFile` 注入。先设置用户实际访问的 HTTPS 地址 `MOBWRITER_PUBLIC_URL`，再设置对应平台的应用凭据。授权令牌用 Fernet 加密保存。用 `cryptography.fernet.Fernet.generate_key()` 生成服务私钥，单独备份。

| 平台 | 平台上创建的应用 | 回调路径 |
| --- | --- | --- |
| GitHub | GitHub App 填写应用 slug、Client ID 和 Client Secret；OAuth App 默认申请公开仓库访问 | `/v1/oauth/github/callback` |
| Cloudflare | OAuth client，token endpoint 选择 client_secret_post，填写已注册的 Pages scope | `/v1/oauth/cloudflare/callback` |
| Vercel | 支持外部安装的 Integration，设置其 slug 和项目权限 | `/v1/oauth/vercel/callback` |

维护者可在运行服务的环境中执行 `python github_setup.py <项目的 GitHub 仓库 HTTPS 网址>`，生成有效期一天的登记链接。项目所有者用同一浏览器打开链接并向 GitHub 确认创建应用后，服务会加密保存应用凭据并开放绑定。此流程需要已配置的 `MOBWRITER_PUBLIC_URL` 和 `MOBWRITER_GRANT_KEY`。

把服务的 HTTPS 地址和上表路径拼成完整回调地址。用户在「我的 → 绑定托管账号」打开系统浏览器，完成授权后返回应用。解除绑定会删除服务保存的授权，用户也可在平台控制台撤销。请在代理上关闭 OAuth 路径的访问日志，避免记录短期授权码。

## 文稿接口

JSON 使用 UTF-8。注册传入 `createSession: false` 时只返回账号名。登录返回 `userId`、`username`、`token`。其余私密操作使用 `Authorization: Bearer <token>`。

| 方法与路径 | 用途 |
| --- | --- |
| `POST /v1/accounts`、`POST /v1/sessions` | 使用 username、password 注册或登录 |
| `DELETE /v1/sessions/current` | 退出登录 |
| `GET /v1/documents?after=0` | 按服务端游标分页取得本账号变更 |
| `GET /v1/documents/{uuid}` | 读取文稿 |
| `PUT /v1/documents/{uuid}` | 保存 baseRevision、kind、title 和 markdown。新文稿 baseRevision 为 0，kind 为 draft 或 manuscript |

文章版本由服务器递增。重试同一份内容会得到现有版本。过期的修改返回 HTTP 409 和当前正文，Android 将本地改动另存成一份编辑副本。编辑私密文稿不会触发公开博客部署。
