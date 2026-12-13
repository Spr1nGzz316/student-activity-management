# 高校学生活动管理系统

目前已实现管理员登录、查看当前账号、刷新恢复会话和退出。活动管理、宣传页、报名和签到待开发。数据库已按概要设计创建八张表。

## 本地运行

需要 JDK 17、MySQL 8、Node.js 24 和 npm。后端使用 Maven Wrapper，前端采用 Vue 3 和 Vite。两端默认只监听本机。

已配置的 Windows 电脑可以在项目根目录分别运行 start-backend.cmd 和 start-frontend.cmd。等后端显示 Started ActivityApplication，再访问 http://127.0.0.1:5173/ 。分别按 Ctrl+C 停止服务。端口占用时先确认是否已启动。

手动开发时分别在两个终端运行以下命令。

```powershell
cd backend
.\mvnw.cmd spring-boot:run
```

```powershell
cd frontend
npm ci
npm run dev
```

## 首次在其他电脑初始化

1. 在 MySQL 新建空库 student_activity_management，字符集 utf8mb4。选中该库执行 database/schema.sql 一次。不要重复执行。
2. 新建本机用户 activity_app，仅授予项目库 SELECT、INSERT、UPDATE、DELETE 权限。
3. 复制 backend/application-example.properties 为同目录 application-local.properties。填写数据库密码与自选管理员初始密码。使用独立随机口令，初始密码至少 12 个字符、最多 72 字节。本地配置不要上传或打包。
4. 从 backend 目录启动。首次启动会创建 admin 并保存 BCrypt 哈希。修改配置不会重置已有管理员的密码。妥善保管初始密码后可移除 app.initial-password。

## 跟读一次登录

1. frontend/src/App.vue 中的 signIn 读取表单，调用 frontend/src/auth.js 的 login。
2. Vite 把 /api 请求转发到 127.0.0.1:8085。GET /api/auth/csrf 由 AuthController 发放当前会话的防跨站请求伪造令牌。
3. POST /api/auth/login 用表单提交 username 和 password，请求头携带 X-CSRF-TOKEN。SecurityConfig 配置的 Spring Security 过滤器负责接收。
4. AdminService.loadUserByUsername 调用 AdminMapper.findHash，通过 MyBatis 参数绑定查询管理员表。Spring Security 用 BCrypt 校验密码。成功返回 204 并建立登录状态，账号或密码错误返回 401，缺少有效令牌返回 403。
5. GET /api/auth/me 根据会话返回 username 和 displayName。刷新页面时 Vue 再查一次。未登录返回 401。
6. POST /api/auth/logout 使会话失效并清除会话 Cookie，成功返回 204。会话保存在后端内存，重启后需要重新登录。

## 验收

两端运行时，在 frontend 目录执行 node test-login.mjs。需要本机 Chrome，默认使用本地配置中的初始密码，也可通过 ADMIN_TEST_PASSWORD 指定测试密码。测试覆盖匿名访问、防跨站请求伪造、错密码、正确登录、刷新、退出及旧会话失效。截图写入被忽略的 coverage 目录。

前端构建用 npm run build，后端打包用 .\mvnw.cmd package。浏览器测试需单独运行。
