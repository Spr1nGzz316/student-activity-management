# 高校学生活动全流程管理系统

面向校园讲座、宣讲会等活动。管理员在浏览器中发布活动、管理报名名单、组织现场签到并核对到场记录。参与者无需注册，通过分享链接或二维码报名，到场后用报名手机号扫码签到。

[本地运行](#本地运行) · [登录流程](#登录流程) · [活动与报名](#活动与报名) · [现场签到](#现场签到) · [并发控制](#并发控制) · [本地验收](#本地验收) · [云端部署](#云端部署) · [更新与停用](#更新与停用)

## 系统结构

| 模块 | 实现 | 主要职责 |
| --- | --- | --- |
| [管理端和参与端](frontend/src) | Vue 3、Vite | 管理活动、分享报名入口、地图选点、投屏和手机签到 |
| [后端](backend/src/main/java/org/xd/activity) | Java 17、Spring Boot、Spring Security、MyBatis | 登录与改密、权限检查、事务管理和数据访问 |
| [数据库](database/schema.sql) | MySQL | 保存活动、报名、签到及操作历史 |
| [部署](deploy) | Nginx、Docker Compose | 提供 HTTPS 入口、静态页面和 API 转发 |

系统包含 **9 张业务表**，共 67 个业务字段和 13 个外键。管理员、活动类型、活动和附件负责组织活动，报名表保存每次报名，签到设置、凭证、有效记录和操作日志分别记录现场规则、扫码授权、到场状态和修正历史。下图展示主要关系。

```mermaid
erDiagram
    administrator ||--o{ activity : "创建"
    activity_type ||--o{ activity : "分类"
    activity ||--o{ activity_attachment : "包含"
    activity ||--o{ registration : "接受报名"
    activity ||--o| checkin_setting : "配置签到"
    checkin_setting ||--o{ checkin_token : "签发凭证"
    registration ||--o| checkin_record : "当前有效签到"
    registration ||--o{ checkin_operation_log : "保留修正历史"
    administrator ||--o{ checkin_operation_log : "执行修正"
```

## 本地运行

开发环境使用 JDK 17、MySQL 8.4、Node.js 24 和 npm。后端使用项目自带的 Maven Wrapper。前端和后端默认只监听本机。

### 首次配置

1. 在 MySQL 中创建字符集为 `utf8mb4` 的空库 `student_activity_management`。选中该库，执行一次 [database/schema.sql](database/schema.sql)。
2. 创建本机数据库用户 `activity_app`，仅授予该库的 `SELECT`、`INSERT`、`UPDATE` 和 `DELETE` 权限。
3. 将 [backend/application-example.properties](backend/application-example.properties) 复制为同目录下的 `application-local.properties`。在 `spring.datasource.password` 中填写数据库密码，在 `app.initial-password` 中设置独立的管理员初始密码，至少 12 个字符，按 UTF-8 编码不超过 72 字节。

后端首次启动时会创建管理员 `admin`，并在数据库中保存 BCrypt 哈希。妥善保存密码后，可以移除本地配置中的 `app.initial-password`。修改该配置不会重置已有账号的密码。

### 旧版升级

空库只需执行一次 [schema.sql](database/schema.sql)。已有库先备份并核对实际表结构，切勿重跑初装脚本。使用 MySQL 8.0.29 或更高兼容版本，生产编排使用 8.4。

| 迁移 | 变化与适用范围 |
| --- | --- |
| [001](database/migrations/001_fix_activity_type_encoding.sql) | 仅修复匹配的旧版活动类型乱码 |
| [002](database/migrations/002_checkin_refresh_interval.sql) | 签到二维码刷新间隔，默认 30 秒 |
| [003](database/migrations/003_optimistic_versions.sql) | 活动和签到设置的版本号 |
| [004](database/migrations/004_activity_demos.sql) 和 [005](database/migrations/005_demo_operation_epoch.sql) | 旧版辅助功能的历史迁移，不属于九张业务表 |
| [006](database/migrations/006_manual_attendance.sql) | 补签、撤销、扫码限制、操作日志及相关触发器 |
| [007](database/migrations/007_retire_activity_demos.sql) | 退役演示轮次表及活动场景字段，核对九张业务表 |

空库直接使用当前建表脚本，无需重放历史迁移。旧库先核对版本，早于 v006 的库需先升级至 v006。发布过程会校验可恢复备份并在隔离副本上验证迁移，再处理正式库。不要直接在运行中的业务库执行 007。详见 [v007 发布说明](deploy/V007-RELEASE.md) 和[结构核验脚本](deploy/verify-v007.sql)。

### 启动项目

Windows 下可在项目根目录分别运行 [start-backend.cmd](start-backend.cmd) 和 [start-frontend.cmd](start-frontend.cmd)。也可以从项目根目录打开两个 PowerShell 终端，分别执行以下命令。

**终端一 · 启动后端**

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

**终端二 · 启动前端**

```powershell
cd frontend
npm ci
npm run dev
```

后端显示 `Started ActivityApplication` 且前端启动后，打开 [本地登录页](http://127.0.0.1:5173/)。如果端口被占用，先检查是否已经启动过服务。停止时在两个终端分别按 `Ctrl+C`。

## 登录流程

本地开发时，Vite 将 `/api` 请求转发到 `127.0.0.1:8085`。云端由 Nginx 将相同路径转发到后端容器。两种环境下，前端使用同一组接口。

1. [App.vue](frontend/src/App.vue) 中的 `signIn` 读取登录表单并调用 [auth.js](frontend/src/auth.js) 中的 `login`。
2. 前端通过 `GET /api/auth/csrf` 向 [AuthController](backend/src/main/java/org/xd/activity/AuthController.java) 获取当前会话的 CSRF 令牌。
3. 前端向 `POST /api/auth/login` 提交 `username` 和 `password`，在请求头 `X-CSRF-TOKEN` 中携带令牌。[SecurityConfig](backend/src/main/java/org/xd/activity/SecurityConfig.java) 配置的 Spring Security 过滤器接收请求。
4. [AdminService](backend/src/main/java/org/xd/activity/AdminService.java) 调用 [AdminMapper](backend/src/main/java/org/xd/activity/AdminMapper.java) 的 `findHash`，通过 MyBatis 查询管理员表。Spring Security 用 BCrypt 校验密码。成功时建立会话并返回 `204`，账号或密码错误返回 `401`，缺少有效令牌返回 `403`。
5. 登录成功或刷新页面后，前端调用 `GET /api/auth/me` 获取账号和显示名称。未登录时返回 `401`。
6. 退出时，前端重新获取令牌并提交 `POST /api/auth/logout`。后端使会话失效并清除会话 Cookie。会话保存在后端内存中，重启后需要重新登录。

## 活动与报名

1. 登录后点击“创建活动”，填写基本信息、报名截止时间和人数上限。保存后为“未发布”。点击活动名称查看详情。可按名称关键词、类型、状态和活动开始日期组合查询，日期范围包含首尾两天，每页 8 条。
2. 点击“发布”，确认宣传页失效时间，默认为活动结束时间。管理员可以从“分享”中切换下表中的两个入口。复制的链接、二维码、保存的分享图和投屏内容都会跟随当前选择。
3. 参与者无需注册，填写姓名、手机号和学院即可报名。按北京时间判断活动状态。报名截止或满员后停止接受报名，宣传页在有效期内仍可查看。宣传页过期后，公开详情、附件和报名均不可用。
4. 已发布活动可查看“报名名单”，按姓名、学院、完整手机号或尾号后四位查询，也可以按已签到、未签到筛选。名单按报名时间倒序分页，展示姓名、学院、打码后的手机号、报名时间和签到时间。手机号仅用于精确查找，不通过名单接口返回完整号码。
5. 编辑已发布的活动会更新原链接，保留报名记录。人数上限不能调低到已报名人数以下。删除前会要求确认，删除后原链接立即失效。数据库使用软删除，保留历史记录和关联附件。

| 分享方式 | 手机打开的页面 | 适用场合 |
| --- | --- | --- |
| 宣传页 | `/events/{code}` | 查看时间、地点、简介和附件，再点击“立即报名”或扫码报名 |
| 直接报名 | `/events/{code}/register` | 已了解活动，直接填写报名信息 |

“保存分享图”在浏览器内生成带活动信息和二维码的 PNG 图片。活动改期后原二维码仍有效，需要重新保存图片才能更新图上的时间和地点。跨设备扫码请使用已部署的 HTTPS 站点，本地链接里的 `127.0.0.1` 只指向当前设备。

“投屏展示”打开独立的[展示页](frontend/src/ActivityDisplay.vue)。页面可见时每 8 秒刷新人数和状态，不展示报名人的个人信息。直接报名模式下，满员后隐藏二维码，增加名额后可恢复。服务端在每次提交时重新校验剩余名额。

[管理页面](frontend/src/Workspace.vue) 和 [公开页面](frontend/src/PublicActivity.vue) 通过 [接口封装](frontend/src/activities.js) 发起请求。写操作都携带当前会话的 CSRF 令牌。

| 用途 | 接口 |
| --- | --- |
| 列表、类型、详情 | `GET /api/activities`、`GET /api/activities/types`、`GET /api/activities/{id}` |
| 创建、编辑、删除 | `POST /api/activities`、`PUT /api/activities/{id}`、`DELETE /api/activities/{id}` |
| 发布 | `POST /api/activities/{id}/publish` |
| 管理员查看名单 | `GET /api/activities/{id}/registrations?page=1` |
| 管理员搜索名单 | `POST /api/activities/{id}/registrations/search`，请求体包含 `keyword` 和 `page`，手机号不放入 URL |
| 查看公开详情、报名 | `GET /api/public/activities/{code}`、`POST /api/public/activities/{code}/registrations` |

[ActivityService](backend/src/main/java/org/xd/activity/ActivityService.java) 在同一事务内锁定活动行，检查状态、重复报名和剩余名额。报名表的 `(activity_id, phone)` 唯一约束防止同一手机号重复报名。[列表查询](backend/src/main/resources/org/xd/activity/ActivityMapper.xml) 直接统计报名记录。

每场活动最多 4 个附件，支持 PDF、JPG 和 PNG，单个不超过 5 MB。默认保存在后端工作目录的 `uploads/` 下，可用 `APP_UPLOAD_DIR` 指定目录。文件通过接口下载，不直接对外暴露存储目录。

## 现场签到

1. **设置现场。** 管理员在已发布活动一行点击“签到管理”，选择签到起止时间、二维码刷新间隔和半径（米）。在现场点“使用当前位置”设置中心，或展开“手动输入坐标”填写 GPS 原始坐标。若电脑定位不准，可用手机登录管理页设置中心，再由电脑投屏。查看签到记录后返回会保留本次草稿，不会自动保存；关闭管理窗口才丢弃未保存的设置。时间按北京时间计算，包含开始时刻，不含结束时刻。
2. **开启并投屏。** 点“开启签到”，到达预约时段自动展示二维码；立即演示可先点“现在开始”。“投屏签到”在同一管理员会话中新开页面，显示活动名称、地点、签到时间、当前人数和动态码，不展示名单与坐标。管理页和投屏共享一张码，各活动可独立设置每 15、30、60 或 120 秒换码，默认 30 秒。临近签到截止时二维码会提前到期。投屏地址需要登录，参与者应扫描屏幕上的二维码，不能直接复制投屏地址。
3. **扫码与定位。** 参与者扫码进入 `/events/{code}/checkin`，服务器先验码，成功后发放有效期 2 分钟的临时凭证。输入报名手机号，点击“定位并签到”。手机授权后提交本次位置；服务端按球面距离校验是否在半径内，不保存参与人的坐标。手机号填错、定位失败或超出范围可在有效期内重试。旧码过期不影响已签发的凭证。凭证过期、刷新或更换浏览器后需重扫。签到时段结束后，即使凭证仍在有效期内也无法签到。
4. **核对到场。** 在“查看签到记录”或“报名名单”中查看签到时间和未到名单。重复签到不会覆盖原记录。点击“结束签到”并确认，后端立即停止接收；其他投屏页面会在下次刷新时隐藏二维码。修改设置、主动结束都会作废旧码和未用凭证，原记录保留。删除活动后，扫码和提交入口一并失效。

**改期与换码。** 缩短活动时段会同步缩短签到截止时间。若新时段已结束或无法安排签到，将停止签到。以后延长活动不会自动延长或重开签到，须由管理员重新设置。若另一个窗口临时结束活动，未保存的设置仍会保留，恢复后保存时按新时间校验。接口字段 `refreshIntervalSeconds` 仅控制动态码寿命，缺省为 30。页面按后端给出的实际到期时间倒计时并扣除请求耗时，设备调时不会延长它。超过一次常规轮询周期才返回的状态不会拿来展示旧码，从记录页返回也会重新确认后再显示二维码。

**地点与地图。** 雨云部署已在普通首页的「签到管理」提供[受授权和额度控制的高德地图](deploy/MAP-PILOT.md)。授权管理员可独立搜索地点，也可展开底图点选；确认的地点先更新草稿，点保存才写入。活动中心和参与者提交的位置仍使用 WGS-84，高德坐标仅作搜索及展示转换；参与者位置只用于本次距离判断。未获授权或地图服务不可用时，仍可使用浏览器定位或手动设置中心。公开报名、投屏和参与者签到不加载高德；本地模拟验证见[地图开发说明](frontend/dev/AMAP.md)。

| 用途 | 接口 |
| --- | --- |
| 管理员查看状态、到场人数和当前二维码 | `GET /api/activities/{id}/checkin` |
| 保存设置并开启、主动结束 | `PUT /api/activities/{id}/checkin`、`POST /api/activities/{id}/checkin/stop` |
| 扫码换取临时凭证、提交签到 | `POST /api/public/activities/{code}/checkin/scan`、`POST /api/public/activities/{code}/checkin` |
| 已到／未到名单 | 报名名单接口可选 `checkedIn=true` 或 `false`；带关键词时放在查询请求体中 |

[签到服务](backend/src/main/java/org/xd/activity/CheckinService.java) 在获取活动行锁后复核时段、凭证、报名、重复签到和距离。消费凭证与新增签到记录在同一事务中完成，保存失败时一起回滚；`checkin_record.registration_id` 主键保证一条报名最多签到一次。签到窗口与宣传页有效期相互独立。

[动态码](backend/src/main/java/org/xd/activity/CheckinCodes.java) 保存在单实例后端内存中，重启后需重扫新码。手机端将动态码从地址片段取出后移除；临时凭证只在页面内存中使用，数据库仅保存绑定扫码会话的摘要。手机号、临时凭证和坐标均不放在查询字符串里。动态码和浏览器定位可以减少转发旧截图带来的误签，不能证明持机人身份，也不能完全排除实时代签或位置伪造。

### 补签与撤销

活动创建者在「签到管理」中打开「查看签到记录」，核对已报名人员后可手动签到，无需填写原因。结束签到后仍可人工修正。撤销扫码或人工签到时，可选择是否允许该参与者再次扫码。恢复扫码权限不会自动将其标为已签到。

`checkin_record` 只保存当前有效签到。撤销后，`checkin_operation_log` 仍保留操作人、操作时间和变更前后的状态。管理员修正与日志写入在同一事务中完成。

## 并发控制

| 场景 | 处理方式 | 冲突结果 |
| --- | --- | --- |
| 两人争最后一个名额 | [ActivityService.register](backend/src/main/java/org/xd/activity/ActivityService.java) 在读已提交事务中通过 [ActivityMapper](backend/src/main/java/org/xd/activity/ActivityMapper.java) 的 `SELECT ... FOR UPDATE` 锁定活动行，重新读取报名数，再判断并写入 | 后获得锁的请求看到已提交的人数，满员后停止写入 |
| 两份草稿修改同一活动 | 保存时核对 `version`，更新语句要求版本匹配并将版本加一。签到设置单独校验版本 | 旧版本返回 HTTP 409，管理员核对最新数据后再提交 |
| 同一手机号重复报名 | 对 `(activity_id, phone)` 设置联合唯一约束 | 同场活动只保留一条报名，不影响其他活动 |

编辑期间无需一直占用数据库锁。版本检查保护跨请求的草稿，活动行锁保护一次提交内的名额判断和写入。相关[后端自动化测试](backend/src/test/java/org/xd/activity)使用独立测试环境。

## 本地验收

从项目根目录运行后端单元测试和 MySQL 集成测试。集成测试需要已初始化的本地库和管理员，测试事务会回滚。

```powershell
cd backend
.\mvnw.cmd "-Dtest=ActivityValidationTest,ActivityServiceIT,CheckinValidationTest,CheckinServiceIT" test
cd ..
```

启动前后端后，在装有 Chrome 的电脑上从项目根目录运行以下命令。

```powershell
cd frontend
node test-login.mjs
node test-activities.mjs
node test-checkin.mjs
node test-checkin-review.mjs
node test-checkin-map.mjs
cd ..
```

[登录测试](frontend/test-login.mjs) 覆盖匿名访问、令牌、登录、刷新、退出和旧会话失效。[活动测试](frontend/test-activities.mjs) 创建独立测试活动，验证附件回滚、筛选、发布、两种分享图的二维码、手机布局、并发报名、名单访问权限、实时投屏、修改和删除。结束时会软删除本轮测试活动，历史记录仍保留。

[签到测试](frontend/test-checkin.mjs) 在本机 Chrome 中模拟手机尺寸和定位，检查四档间隔、实际换码、二维码解码、授权拒绝、范围内外重试、重复和并发提交、名单筛选及结束后失效。回归包括改期后旧码不能复活、延迟 1.6 秒返回的过期码不能显示、往返记录页不能丢失或保存草稿。[多窗口复测](frontend/test-checkin-review.mjs) 另验证改期期间迟到的快照、恢复活动后草稿与新截止时间、手机时钟回拨。测试仅访问本机，使用虚构信息并软删除测试活动。后端集成测试用可推进的时钟验证四档换码和 2 分钟凭证边界。[地图独立测试](frontend/test-checkin-map.mjs) 使用模拟地图和模拟活动，无需真实密钥，不能代替现场真机验收。

本地测试优先读取环境变量 `ADMIN_TEST_PASSWORD`，否则读取本地配置中的 `app.initial-password`。截图保存在 Git 忽略的 `frontend/coverage/` 目录。构建项目时不会自动运行浏览器测试。

**手机实测**：本机浏览器允许在回环地址使用定位，但手机无法通过电脑的 `127.0.0.1` 访问系统。前后端同步部署到持有效证书的 HTTPS 站点后，先用测试信息报名，再在会场设置中心并投屏。用手机扫描，先拒绝定位、再授权重试，核对签到成功和名单时间；随后结束签到，确认另一台手机上未提交的旧页面不能继续签到。模拟定位不代替真机与现场精度验证。

## 云端部署

[Docker Compose 配置](deploy/compose.yaml) 在一台服务器上运行三个服务。浏览器通过 HTTPS 访问 Nginx，后端和数据库端口仅在容器网络内使用。

| 服务 | 作用 | 访问方式 |
| --- | --- | --- |
| `web` | Nginx 提供 Vue 静态页面、处理 HTTPS 并转发接口请求 | 对外开放 80 和 443 |
| `api` | Spring Boot 处理会话、活动、附件和报名 | Nginx 访问 `api:8085` |
| `db` | MySQL 8.4 保存业务数据 | 后端访问 `db:3306` |

### 准备部署文件

在开发电脑的项目根目录打开 PowerShell，分别构建前后端。

```powershell
cd backend
.\mvnw.cmd package
cd ..\frontend
npm ci
npm run build
cd ..
```

首次部署时在服务器上创建 `/opt/activity/`。构建成功后按下表上传文件，保留 Shell 脚本的 LF 换行符。

| 开发电脑上的文件 | 服务器上的位置 |
| --- | --- |
| [deploy/](deploy/) 中的脚本、模板、授权 SQL 和 Compose 配置 | 直接放在 `/opt/activity/` 下 |
| [database/schema.sql](database/schema.sql) | `/opt/activity/schema.sql` |
| `backend/target/activity-0.1.0.jar` | `/opt/activity/activity.jar` |
| `frontend/dist/` | `/opt/activity/dist/`，确保其中有 `index.html` |

无需上传本机数据库或 `application-local.properties`。不要把密码、`.env`、SSH 私钥或证书私钥提交到 Git。

### 首次启动与 HTTPS

本项目在带公网 IPv4 的 Ubuntu 24.04 服务器上部署。请先准备 Docker、Docker Compose、OpenSSL 和 systemd，并将 Certbot 5.11 安装到虚拟环境 `/opt/activity-certbot`。脚本会调用 `/opt/activity-certbot/bin/certbot`。确保公网可访问 TCP 80 和 443，且这两个端口未被其他服务占用。

在服务器上以 root 身份执行以下命令。将示例地址 `192.0.2.10` 替换为服务器的公网 IPv4，并在同一终端中继续操作。

```bash
cd /opt/activity
ip=192.0.2.10
bash bootstrap.sh "$ip"
docker compose ps
```

[bootstrap.sh](deploy/bootstrap.sh) 首次运行时在服务器的 `/opt/activity/.env` 中生成独立的数据库密码和管理员初始密码。MySQL 在空数据卷上依次执行建表和[授权脚本](deploy/grants.sql)。等 `db` 显示 `healthy`，并确认 `api` 和 `web` 均在运行。

[enable-tls.sh](deploy/enable-tls.sh) 会自动接受 Let's Encrypt 服务条款，使用公网 IP 申请短期证书，并配置每日两次的续签检查。确认同意条款后再执行。

```bash
bash enable-tls.sh "$ip"
systemctl list-timers activity-renew.timer --no-pager
curl -I "https://$ip/"
```

首页应返回 `200`。保留 80 端口供证书验证使用，其他 HTTP 请求会跳转到 HTTPS。续签成功后，[reload-tls.sh](deploy/reload-tls.sh) 会检查 Nginx 配置并重新加载证书。

### 云端验收

在浏览器中通过 HTTPS 访问服务器公网 IP。首次登录使用账号 `admin`，初始密码取自服务器 `.env` 中的 `ADMIN_INITIAL`。确认能进入管理工作台，刷新后仍保持登录，退出后再次刷新会回到登录页。请在非投屏环境下查看初始密码。

已上线的站点可用手机从宣传页进入报名页，使用虚构信息试报，然后回管理页点击“查询”确认人数。自动复测时，需在当前终端用环境变量临时提供云端管理员密码 `ADMIN_TEST_PASSWORD`，在 `frontend` 下执行 `node test-activities.mjs --server https://192.0.2.10`，将示例地址换成自己的服务器。云端测试会真实写入数据，只在自己的验收环境运行。

## 更新与停用

GitHub 推送和云端发布相互独立。每完成一项可用功能，先在本地测试并重新构建有改动的部分，再发布并通过公网复测。首次部署并启用 HTTPS 后，可以从项目根目录运行 [发布脚本](deploy/publish.ps1)。将示例 IP 和密钥路径替换为自己的配置，先核对服务器主机指纹并存入 SSH 的已知主机列表。

```powershell
$expectedJar = Read-Host '请输入已核实的服务器当前 activity.jar 的 SHA-256'
$expectedIndex = Read-Host '请输入已核实的服务器当前 dist/index.html 的 SHA-256'
.\deploy\publish.ps1 -Server 192.0.2.10 -IdentityFile "$HOME\.ssh\activity" -ExpectedJar $expectedJar -ExpectedIndex $expectedIndex
```

可选 `-InterfaceAlias WLAN` 指定出口网卡，`-PackageOnly` 只打包。脚本从已有的构建产物中选取 JAR、页面静态文件、Compose 配置和发布所需脚本与模板，通过 SSH 传输并校验摘要。[服务器脚本](deploy/publish.sh) 先备份旧版本到 `/opt/activity/backups/`，按需重建后端，验证接口后切换前端页面。切换过程出现错误时尝试恢复旧版本。后端重启后需要重新登录。

- 更新云端实例时核对应用版本和数据库结构。回退应用不会自动恢复数据库，涉及删表或删列时需使用匹配的应用和数据库备份。
- 单独备份上传附件及环境配置，保留数据库卷。不要使用 `docker compose down -v` 停用项目。
- 如有其他站点共用证书，保留 Nginx、证书续签及重载钩子。只暂停本系统后端时，在服务器的 `/opt/activity/` 下执行 `docker compose stop api`。
