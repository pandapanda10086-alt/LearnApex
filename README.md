# LearnApex

本仓库的第一周骨架包括 Vue 状态页、Spring Boot 业务入口、Python FastAPI 健康接口、MySQL 首批 Flyway 迁移、Redis 容器和题库关系样例。

## 本地启动与验收

安装支持 Linux 容器的 Docker 和 Compose。PowerShell 下执行以下命令。首次使用时可保留样例占位密码做本地一次性冒烟，也可编辑 deploy/.env 后让下方 DEMO_PASSWORD 取同样的值。Compose 只向本机回环地址发布状态页和演示接口。

```powershell
Copy-Item deploy/.env.example deploy/.env
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build
$env:DEMO_PASSWORD = 'replace-with-local-demo-password'
python deploy/smoke.py
python -m unittest discover -s algorithm -v
```

打开 http://127.0.0.1:5173。服务启动后点重新检查。可用 Compose 的 stop algorithm 模拟 Python 失联，再用 start algorithm 恢复。完成后运行 docker compose --env-file deploy/.env -f deploy/compose.yml down，默认保留数据库卷。演示密码在初次写入账号时生效，后续启动不会覆盖既有密码。

合并检查位于 .github/workflows/checks.yml。流水线用独立 MySQL 卷运行迁移，验证服务链和演示角色访问。工作分工和验收标准见 docs/week-01.md。

## 登录与权限

使用 demo_student、demo_teacher、demo_admin 登录本地 Compose 环境，密码取 deploy/.env 的 DEMO_PASSWORD。课程 1001 对教师已授权且已发布，1002 是未分配给该教师的草稿。正式部署应关闭 demo profile，配置真实账户与 HTTPS。会话默认使用 Secure、HttpOnly、SameSite=Lax cookie，只有本地 HTTP Compose 将 Secure 关闭。退出删除当前 Redis 会话。改密或停用递增 MySQL 的会话版本，所有旧会话随后均被拒绝。写操作使用登录或 /api/v1/auth/me 返回的 CSRF token。

冒烟脚本会改教师密码并停用学生，仅在一次性演示库里运行。GitHub Actions 每次启动独立数据库，适用于重复运行这组用例。使用既有本地库时可通过 Docker Compose 的项目名隔离出新的测试实例。
