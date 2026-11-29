# 部署与 CodeArts 交接

## 单机启动

使用 Docker 和 Compose v2。在项目根目录把 `.env.example` 复制为 `.env`，并填写以下变量。Compose 会在启动前检查必填值。

| 变量 | 用途 |
|---|---|
| `MYSQL_ROOT_PASSWORD` | MySQL 管理口令，供建库和维护使用 |
| `DB_PASSWORD` | 应用专用 `campus_bounty` 数据库账号口令 |
| `JWT_SECRET` | 至少 32 字节的随机 JWT 签名密钥 |
| `BOUNTY_ADMIN_USERNAME` | 初始化管理员的用户名，最长 20 个字符 |
| `BOUNTY_ADMIN_PASSWORD` | 管理员初始密码，12 至 32 个字符，且不超过 72 个 UTF-8 字节 |
| `FRONTEND_PORT` | 可选，默认 `5173` |

```powershell
Copy-Item .env.example .env
# 填好 .env 后执行
docker compose up -d --build
docker compose ps
```

访问 `http://127.0.0.1:5173/`，用初始化账号登录并打开 `/admin`。MySQL 和 Spring Boot 只加入 Compose 内部网络。Nginx 同源代理 API、图片和私信 WebSocket，MySQL 数据和上传文件分别保存在命名卷中。

空 MySQL 卷首次启动时自动执行 `schema.sql`。复用现有数据库前，按 [数据库升级说明](../frontend/README.md#后端配置与数据库升级)准备备份并执行对应迁移。`docker compose down` 保留命名卷。

应用在启动时按环境变量创建管理员。重复启动时已有同名管理员沿用原密码，已有同名学生会使启动失败。非 Compose 启动也可通过这两个环境变量指定管理员。

## 对象存储（多人协作必需）

**问题**：默认 `STORAGE_MODE=local`，上传文件只落在启动后端那台机器的 `uploads/` 目录。数据库是共享的（`application.yml` 默认连 `mysql5.sqlpub.com`），但文件不是——于是别人打开帖子或申诉详情时，`/uploads/xxx.png` 在本地 404，表现为破图。

**做法**：把存储切到 S3 兼容对象存储，任意机器都能取到同一份文件。接口契约保持 `/uploads/<uuid>.<ext>` 不变，后端对该路径返回 `302` 跳转到桶地址，因此**不需要改数据库、不需要改前端、不需要迁移存量路径**。

| 变量 | 说明 |
|---|---|
| `STORAGE_MODE` | `local`（默认）或 `s3` |
| `STORAGE_ENDPOINT` | 服务地址：COS `https://cos.ap-guangzhou.myqcloud.com`；七牛 `https://s3-cn-east-1.qiniucs.com`；MinIO `http://host:9000` |
| `STORAGE_REGION` | COS `ap-guangzhou`；七牛 `cn-east-1`；MinIO `us-east-1`；R2 `auto` |
| `STORAGE_BUCKET` | 桶名，COS 需带 APPID 后缀（如 `campus-bounty-1250000000`） |
| `STORAGE_ACCESS_KEY` / `STORAGE_SECRET_KEY` | 访问密钥，只放环境变量或 `application-local.yml`，不入库 |
| `STORAGE_PUBLIC_BASE_URL` | 公有读桶填桶域名；留空则改签临时地址（私有读） |
| `STORAGE_PRESIGN_TTL` | 预签名有效期，默认 `PT1H` |
| `STORAGE_FORCE_PATH_STYLE` | 腾讯云 COS 必须 `false`（虚拟主机风格），否则 403 `must be addressed using COS virtual-styled domain`；本地 MinIO 用 `true` |

以腾讯云 COS 为例：

```bash
STORAGE_MODE=s3
STORAGE_ENDPOINT=https://cos.ap-guangzhou.myqcloud.com
STORAGE_REGION=ap-guangzhou
STORAGE_BUCKET=campus-bounty-1250000000
STORAGE_ACCESS_KEY=<SecretId>
STORAGE_SECRET_KEY=<SecretKey>
# 公有读桶填桶域名；私有读桶留空，改签临时地址
STORAGE_PUBLIC_BASE_URL=
# COS 固定 false
STORAGE_FORCE_PATH_STYLE=false
```

桶权限选「公有读私有写」时填 `STORAGE_PUBLIC_BASE_URL`；若桶是私有读，留空该变量，后端会为每次访问签发带签名的临时链接。

**本地开发怎么填**：不需要改 IDEA 运行配置，把上述内容写进仓库根目录的 `storage-local.properties` 即可。该文件已被 `.gitignore` 排除，`application.yml` 通过 `spring.config.import` 自动加载，工作目录是模块目录或仓库根目录都能命中。模板见根目录的 `storage-local.properties.example`。

**队友拉取代码后必做**：`storage-local.properties` 不进 Git，所以别人 `git pull` 下来默认仍是 `local` 模式——他上传的图片别人看不到，别人已传进桶的图片在他那里也会 404，整个应用看起来像坏了。每人三步：

1. 复制 `storage-local.properties.example` 为 `storage-local.properties`；
2. 向维护者索取桶名、地域、密钥（私聊或群文件传递，**不要提交进 Git**），按模板填好；
3. 重启后端，确认控制台打印 `文件存储：对象存储 bucket=...`；若打印 `文件存储：本地目录 ...`，说明文件没被加载或键名有误。

若不想给每人发密钥，也可以只让一台机器长期跑后端，其他人把 `BOUNTY_API_ORIGIN` / `ADMIN_API_ORIGIN` 指向它，这样谁都不需要配存储。

切换后注意两点：

1. **历史文件不会自动搬迁**。旧数据里的 `/uploads/xxx` 仍指向各人本机磁盘，只有上传者自己能看到；演示前建议重新上传，或手工把存量文件同步进桶的 `uploads/` 前缀。
2. **保留本地兜底**。`MediaController` 的解析顺序是「本机文件 → jar 内演示图 → 对象存储」，所以 `demo-evidence/` 演示图不受影响，也不要求桶里存在这些文件。

验证方式：在 A 机器上传一张图，拿返回路径到 B 机器访问 `http://<A 的地址>:8080/uploads/<文件名>`，应看到 `302` 并最终显示图片；同时确认桶内出现 `uploads/<uuid>.<ext>` 对象。

## CodeArts 交接

以同一 Git 提交构建后端和前端镜像，并按提交标识打版本标签。将镜像发布到目标项目的镜像仓库，将 `compose.yaml`、数据库初始化脚本和本说明交给部署任务。

在 CodeArts 的目标环境中以受保护变量注入数据库、JWT 和管理员配置，并设置 `BOUNTY_BACKEND_IMAGE` 与 `BOUNTY_FRONTEND_IMAGE` 为对应的镜像标签。目标主机配置镜像仓库访问权限后，执行 `docker compose pull mysql backend frontend` 和 `docker compose up -d --no-build`。对已有环境升级时先完成数据库备份与迁移。需要从主机外访问时，通过主机的 HTTPS 入口转发到 Compose 暴露的本地端口。

验收时记录 CodeArts 构建与部署任务、Git 提交、镜像标签、目标环境和冒烟结果。冒烟覆盖首页、学生登录、管理员登录、图片上传与私信连接。本文件是可执行交接说明，当前仓库尚无实际 CodeArts 运行记录。
