# LearnApex 试点实验预注册草案

本文件冻结首次试点的比较口径。自适应与固定题序使用相同课程、可用题库版本、题量和时限。正式试点尚待教师确认和数据授权。

| 实验 | 对照 | 主要指标 | 纳入条件 |
|---|---|---|---|
| 测评 | 固定题序和自适应 | 诊断宏平均 F1、实测覆盖率、服务端耗时 | 有独立固定卷或教师真值，记录缺失和超时 |
| 推荐 | 热门、UserCF、ItemCF、原融合、融合加 BKT | HitRate@10、NDCG@10、冷启动分组 | 训练截止时间早于留出交互，候选集合一致 |
| 复习 | 固定间隔和 SM-2 | 同知识点新题的延迟复测正确率 | 按相同复测窗口统计，记录到期和未参加人数 |

正式采集前冻结课程、是否分层、时间范围、题版、随机种子和策略版本。使用脱敏编号与稳定批次 ID。记录是否首次参加、分组、题目版本、计划模式、题序、判分、实际作答时间、超时状态及参照结论。题目区分度只对共同作答的锚题或固定卷计算。推荐消融仅关闭 BKT 贡献，复习消融将动态调度替换为固定间隔。

当前 demo 采用 BKT 初始概率 0.25、学习概率 0.10、猜测概率 0.20、失误概率 0.10。证据有测评判分或复习判分。学习事件作为曝光记录。仅在版本的各可行解法共有知识点有判分更新。SM-2 演示中答对映射质量等级 4，答错映射 2。

运行既有合成预跑可用 `python algorithm/experiment_pilot.py`。该脚本当前结果属于合成数据。正式实验的真实数据、持续观察与结项材料需要分别留证。

### 离线分析数据格式

运行 python algorithm/pilot_analysis.py 路径。输入为仅保留脱敏数据的 JSON。assessment 记录 mode、questions、durationSeconds、按知识点 ID 映射布尔真值的 truth，以及 prediction。anchors 记录 user、question、anchor、correct 和剔除此题的 scoreExcludingItem。reviews 记录 policy、novelItem 和 correct，correct 缺失或为 null 表示未取得复测结果。只有提前确认在规定复测窗口内的记录才应进入 reviews。脚本导出 SHA-256、样本量、缺失、题量、耗时、覆盖率、已知预测的宏平均 F1、锚题上下组区分度和新题正确率。区分度在极端两组评分并列时留空。含保密内容的快照留在受控目录。

推荐对照可在同一快照追加 cutoff（带时区）、当时有效的 courses 列表、events（at、user、course、progress）和可选的 preCutoffSignals（at、user、course、weak、probability）。只读取切分前的训练和薄弱证据。留出交互用于判定命中。输出五种策略在全部、冷启动和有历史学生上的 HitRate@10 与 NDCG@10。

分组前准备含 seed 和 participants 的 JSON。每位参与者用脱敏 user 与 stratum 表示。运行 python algorithm/pilot_assignment.py 路径，保存输出及 rosterSha256。同一层内两组人数差至多 1。测评分组和复习分组独立，实际班级名单在参与授权完成后冻结。分组脚本输出计划分组，当前站点仍由教师按试点安排发放对应计划。
