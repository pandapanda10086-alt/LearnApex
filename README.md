# LearnApex

本仓库提供 LearnApex 课程演示版。Vue 提供教师与学生页面，Spring Boot 负责认证和课程业务，MySQL 保存课程与进度，Redis 保存会话，Python 提供算法服务入口和题库关系样例。

## 本地启动与验收

安装支持 Linux 容器的 Docker 和 Compose。PowerShell 下执行以下命令。首次使用时可保留样例占位密码做本地一次性冒烟，也可编辑 deploy/.env 后让下方 DEMO_PASSWORD 取同样的值。Compose 只向本机回环地址发布演示站点。

```powershell
Copy-Item deploy/.env.example deploy/.env
docker compose --env-file deploy/.env -f deploy/compose.yml up -d --build
$env:DEMO_PASSWORD = 'replace-with-local-demo-password'
python deploy/smoke.py
python -m unittest discover -s algorithm -v
```

打开 http://127.0.0.1:5173。服务启动后可以登录。服务链状态可访问 /api/v1/status 查看。完成后运行 docker compose --env-file deploy/.env -f deploy/compose.yml down，默认保留数据库卷。演示密码在初次写入账号时生效，后续启动不会覆盖既有密码。

合并检查位于 .github/workflows/checks.yml。流水线用独立 MySQL 卷运行迁移，验证服务链和演示角色访问。工作分工和验收标准见 docs/week-01.md。

## 登录与权限

使用 demo_student、demo_teacher、demo_admin 登录本地 Compose 环境，密码取 deploy/.env 的 DEMO_PASSWORD。课程 1001 对教师已授权且已发布，1002 是未分配给该教师的草稿。正式部署应关闭 demo profile，配置真实账户与 HTTPS。会话默认使用 Secure、HttpOnly、SameSite=Lax cookie，只有本地 HTTP Compose 将 Secure 关闭。退出删除当前 Redis 会话。改密或停用递增 MySQL 的会话版本，所有旧会话随后均被拒绝。写操作使用登录或 /api/v1/auth/me 返回的 CSRF token。

冒烟脚本会改教师密码并停用学生，仅在一次性演示库里运行。GitHub Actions 每次启动独立数据库，适用于重复运行这组用例。使用既有本地库时可通过 Docker Compose 的项目名隔离出新的测试实例。

## 课程演示

启动本地 Compose 后访问 http://127.0.0.1:5173。演示账号密码见 deploy/.env。

1. 用 demo_teacher 登录，在「我的课程」新建课程并打开它。新建章节，录入正文，添加 HTTPS 资源链接。依次发布资源、章节和课程。发布课程至少需要一个已发布章节。
2. 用 demo_student 登录，搜索刚发布的课程。打开章节，输入 65 并保存学习进度，然后刷新页面。详情会恢复到上次保存的已发布章节，并显示 65%。之后保存低于 65% 的值，累计进度仍显示 65%。
3. 教师归档资源或章节后，学生详情会隐藏对应内容。归档整个课程后，学生检索和详情均不可见，教师可查看归档内容。旧进度保留。课程归档后为只读。
4. python deploy/smoke.py 可在独立演示库复验流程。脚本会新建并归档一门课程，还会改教师密码并停用学生，请使用一次性环境。

首个演示版可维护章节正文与 HTTPS 链接资源，学生手动保存百分比进度。相同学生重复发送同一事件编号和内容只写入一条记录。同一编号用于不同内容时返回 409。

## 首批题目复核

首批题目见 algorithm/fixtures/teacher-review.json，面向「集合与关系」课程，共 4 个知识点、6 道题，覆盖单选、多选和判断。在独立演示库启动服务并设置 DEMO_PASSWORD 后，执行 python deploy/smoke.py --prepare-bank。脚本使用 demo_teacher 创建并送审样例，供教师实际复核。

1. 审核教师用 demo_reviewer 登录并进入「集合与关系」的题库。真实环境中由管理员在课程题库面板按现有教师账号授权。
2. 逐题核对题干是否有歧义、答案是否完整、解析是否支持答案、难度是否匹配课程、每组知识点是否能独立解释对应解法。组合内知识点共同使用，多行代表不同组合。
3. 填写意见并选择通过或退回。作者无法审核自己的版本。退回后可复制为下一版并重新送审，意见保留在原版本。
4. 教师发布审核通过的版本。旧生效版本会保留在历史中，新版发布前学生及后续测评的当前版本指针不会切换。题库管理接口仅向授权教师和管理员开放。

样例仅供准备首批审核。自动化冒烟的通过或退回是流程测试，真实教师复核意见应在题库工作台录入。

## 测评、推荐、答疑和资源导入

- 教师发布题库版本后，在课程中的「自适应测评」填写计划名称、题数（1–10）与时长（60–3600 秒），构建后检查算法版本、输入摘要和产物摘要，再发布。选题优先覆盖新知识点，随后按作答调整难度。每个学生每个计划保留一次会话，重新进入同一计划会续答或查看报告。
- 试题内容和选题树绑定到构建时的已发布版本。报告的实测依据是各组合共同包含的知识点。推断来自答对题目的与关系后继，其他知识点标作未知。班级统计的薄弱条件为至少两次实测且正确率低于 60%。
- 教师可以给章节关联知识点编号。学生完成测评后，推荐优先展示与薄弱点匹配的已发布章节资源，同课程的已发布资源可作为补充。热门回退按近七日参与人数排序。设置至少 24 字符的稳定 RECOMMENDATION_SALT 后，管理员可手动训练，系统也会每天北京时间 02:00 训练。匿名键使用 HMAC，成功批次保存快照和摘要，训练失败保留上次成功批次。
- 启用真实答疑和 CSV 预检时，在 deploy/.env 设置 MODEL_CHAT_URL、MODEL_API_KEY、MODEL_NAME、IMPORT_ALLOWED_HOSTS 和 RECOMMENDATION_SALT。MODEL_CHAT_URL 是供应商兼容 Chat Completions 的完整 HTTPS 地址。IMPORT_ALLOWED_HOSTS 为允许使用的 HTTPS 主机名，逗号分隔。使用 -f deploy/compose.yml -f deploy/compose.features.yml 启动。导入表头为 courseId,lessonId,title,url,source,license，采用 UTF-8，每行一条记录，字段内逗号用双引号包裹。成功提交后教师可审阅并发布导入的草稿资源。
- CI 使用 deploy/compose.ci.yml 中的本地流式模型替身。测试覆盖流式返回、历史恢复、超时、限流和删除。真实第三方模型需要由部署方配置供应商参数后联测。

DeepSeek 使用 OpenAI 兼容接口。环境模板已预填完整地址和模型 ID deepseek-flash，密钥留空。在本地 deploy/.env 配置密钥后使用上述功能覆盖配置启动。学习答疑请求采用非思考模式，并限制单次生成长度。

## 补充课程演示数据

在启用了 demo 配置的本机站点运行 python deploy/seed_demo_courses.py，按提示输入演示密码。脚本通过正常业务接口导入「Python 数据处理入门」和「MySQL 查询与教学数据统计」。每门包含 3 节课、3 条官方资源、6 个知识点、9 道题和一份 6 题诊断测评。脚本会使用独立演示审核账号完成样例审核，再发布课程。可重复运行，已导入的样例按标题、知识点编码、题干和计划名称匹配。

## 掌握度、复习和班级试点

学生提交测评答案后，系统记录 BKT 掌握度变化。学习事件只计为曝光。有多组可行解法时，只有各组共有的知识点进入判分证据。学生在「掌握度与复习」可以查看变化、重做错题或选择同知识点新题。复习结果按 SM-2 演示规则计算下次到期时间。教师构建计划时可以选择固定题序或自适应。站内通知在打开或刷新时整理测评发布、审核结果与到期错题。

管理员在课程详情建立班级，指定已获课程授权的教师并添加学生。该教师在「班级学情」查看掌握度分布和近 7 天参与情况。教师可上传 5 MB 以内的 PDF、PNG 或 JPEG，上传后按草稿资源发布或归档。学生点击「就本节提问」时，新会话绑定当前已发布章节。

启用邮件功能需要使用 deploy/compose.features.yml，并在本地环境配置 SPRING_MAIL_HOST、SPRING_MAIL_PORT、SPRING_MAIL_USERNAME、SPRING_MAIL_PASSWORD 和 ACCOUNT_MAIL_FROM。SMTP_AUTH 和 SMTP_STARTTLS 默认开启。注册验证和重置密码代码通过邮件发送，生产密钥写入部署环境。研究采集口径、脱敏快照和离线评估命令见 docs/pilot-protocol.md。
