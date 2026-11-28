# 代码导读：GaussDB → Oracle 多任务同步（按业务日期）

> 面向第一次接触这个工程的人。读完你应该能在 30 分钟内定位到"改哪里"，并知道为什么这么设计。

---

## 0. 三十秒理解

三层结构：**连接 → 任务 → 表链**。没有时间窗口，只有"目标日期"。

```
多个任务各自调度（各自 cron、各自锁）
  └─ 任务 order-migration：gauss → oracle，表链 orders → orderItems
  └─ 任务 member-sync    ：gauss → oracle，表链 members

单个任务的一次执行：
  目标日期 = 昨天（或 ?date= 指定）
  → 按依赖顺序跑表链
  → 每表 WHERE biz_date = 目标日期 AND id > 游标 ORDER BY id LIMIT n
  → 每页一条 MERGE
  → 上游失败，下游跳过
```

- **没有任务表/水位表**：目标日期由时钟推导，MERGE 保证幂等；
- **表链和 SQL 在代码里**，任务只描述"什么时候跑、跑哪一组表"；
- **任务之间完全隔离**。

---

## 1. 全景图

### 1.1 分层

```
        ┌────────────────────────────────────────────────────┐
 运维    │ ops/OpsController   /ops/tasks /ops/cron /ops/run   │
        └──────────────────────┬─────────────────────────────┘
                               │
        ┌──────────────────────▼─────────────────────────────┐
 调度    │ config/DynamicCronConfig   每个任务一个 Trigger     │
        └──────────────────────┬─────────────────────────────┘
                               │
        ┌──────────────────────▼─────────────────────────────┐
 任务    │ core/TaskPlanner  把 Job 组装成任务并校验           │
        │ core/TaskPlan     任务的运行时定义                  │
        │ core/TaskRunner   任务级锁 · 目标日期 · 表链 · 跳过  │
        └──────────────────────┬─────────────────────────────┘
                               │  任务内按拓扑顺序
        ┌──────────────────────▼─────────────────────────────┐
 表链    │ OrdersSyncJob ──dependsOn──▶ OrderItemsSyncJob      │
        │ MemberSyncJob（另一个任务，互不相干）                │
        │ job/JobGraph   依赖校验 + 拓扑排序                   │
        └───────┬────────────────────────────────┬───────────┘
                │ 读                              │ 写
        ┌───────▼───────────┐          ┌─────────▼───────────┐
 数据    │ *SourceMapper      │          │ *TargetMapper        │
        │ 固定分页 SQL       │          │ 固定 MERGE           │
        └───────┬───────────┘          └─────────┬───────────┘
                │                                │
        ┌───────▼───────────┐          ┌─────────▼───────────┐
 连接    │ Druid 源池          │          │ Druid 目标池         │
        └───────────────────┘          └─────────────────────┘
```

### 1.2 启动时序

```
SyncApplication
  └─ 绑定 SyncProperties（sync.*）
       └─ DataSources        为源/目标建 Druid 池（initialSize=0）
            └─ MybatisConfig 每个源/目标一个 SqlSessionFactory；目标额外 BATCH + 事务模板
                 └─ 各 SyncJob 构造时按 task 的源/目标取自己的 Mapper
                      └─ TaskRunner  ← TaskPlanner 分组 + 校验 + 拓扑排序
                           └─ DynamicCronConfig  为启用的任务注册 Trigger
                                └─ DemoDataInitializer  H2 演示时建表灌数据
```

启动日志会打印任务清单和表链：

```
任务 order-migration [订单迁移] gauss -> oracle，2 张表，cron=0 15 2 * * ?
  表链: orders, orderItems(依赖[orders])
```

### 1.3 运行时序

```
Trigger（某任务）
  → TaskRunner.run(taskId, null)
      → 取任务级锁（同任务并发则跳过）
      → targetDate = 昨天（或调用方指定）
      → 遍历表链：
          ├─ 上游失败/被跳过 → 记 SKIPPED
          └─ job.sync(targetDate)
               → fetchPage(targetDate, cursor, readPageSize)      固定 SQL
               → 按 writeBatchSize 切块，每块一个事务：
                    for row: mapper.mergeOne(row)      单行 MERGE
                    flushStatements()                   真正发给数据库
               → 游标 = 本页最后一行的主键
      → 打印：成功 N / 失败 M / 跳过 K / 共 R 行
  → 释放锁
```

---

## 2. 每个文件是干什么的

### 入口 / 配置

| 文件 | 行数 | 职责 | 什么时候改 |
|---|---|---|---|
| `SyncApplication.java` | 23 | 启动类，排除单数据源自动装配 | 加全局注解 |
| `config/SyncProperties.java` | 333 | `sync.*` 映射：sources / targets / tasks / Druid | 加配置项 |
| `config/DataSources.java` | 140 | 每个源/目标一个 Druid 池；占位符校验 + 密码解密 | 调池参数 |
| `config/MybatisConfig.java` | 64 | 每源/目标一个原生 `SqlSessionFactory`（MP core 的 Configuration + Builder） | **加表要把 Mapper 加进 `cfg.addMapper`** |
| `config/SqlTemplates.java` | 36 | 按名字取源的 / 目标的 `SqlSessionFactory` | 一般不动 |
| `config/DynamicCronConfig.java` | 125 | **每个任务**一个 Trigger，cron 可运行时改并落盘 | 改调度 |
| `config/DruidStatConfig.java` | 26 | `/druid/*` 监控页，默认仅本机 | 加鉴权 |
| `config/DemoDataInitializer.java` | 199 | 本地演示：H2 建表 + 灌样例数据（`demo-init`） | 改演示数据 |

### 核心工具

| 文件 | 行数 | 职责 |
|---|---|---|
| `core/TaskParams.java` | 120 | 任务参数读取：字符串/整数/布尔、日期写法解析、只读拷贝 |
| `core/Mybatis.java` | 40 | 管理 `SqlSession`：读（自动提交）/ 写（BATCH + flush + commit/rollback） |
| `core/RunRecord.java` | 110 | 一次执行记录（状态/日期/尝试次数/行数/错误） |
| `core/RunRecordStore.java` | 150 | NDJSON 追加、按日期查最新、过期清理 |
| `core/TaskTimeoutException.java` | 13 | 任务超时信号 |
| `config/PasswordResolver.java` | 96 | 数据库密码解密（Druid RSA，公钥解密） |
| `tools/PasswordTool.java` | 75 | 命令行生成密钥对与密文 |

### 任务层

| 文件 | 行数 | 职责 | 什么时候改 |
|---|---|---|---|
| `core/TaskPlanner.java` | 79 | Job → 任务分组与校验（任务存在、同源同目标、源/目标已配置） | 改校验规则 |
| `core/TaskPlan.java` | 62 | 任务运行时定义：id/name/源/目标/cron/表链 | 一般不动 |
| `core/TaskRunner.java` | 236 | 任务级锁、目标日期、表链执行、失败跳下游、**超时、自动重试、落执行记录** | 改重试/超时策略 |

### 表链层

| 文件 | 行数 | 职责 | 什么时候改 |
|---|---|---|---|
| `job/TableSyncJob.java` | 38 | 接口：`taskId/id/sourceName/targetName/dependsOn/sync(targetDate)` | 一般不动 |
| `job/JobGraph.java` | 110 | 依赖校验（缺 id、循环、跨任务、重复）+ 拓扑排序 | 改校验规则 |
| `job/AbstractKeysetSyncJob.java` | 77 | 游标分页 + 切批 + 周期进度日志；会话与事务交给子类（`core/Mybatis`） | 改读写批大小、进度日志间隔、游标策略 |
| `job/OrdersSyncJob.java` | 74 | 任务 order-migration 第 1 环（父表） | 复制它加表 |
| `job/OrderItemsSyncJob.java` | 81 | 任务 order-migration 第 2 环（子表，`dependsOn(["orders"])`） | 加子表时复制 |
| `job/MemberSyncJob.java` | 74 | 任务 member-sync（独立 cron） | 加任务时复制 |

### SQL / 数据

| 文件 | 行数 | 职责 |
|---|---|---|
| `mapper/OrderSourceMapper.java` | 33 | 父表：`order_date = ?` + `order_id > ?` 游标 |
| `mapper/OrderTargetMapper.java` | 33 | 父表 MERGE（整页 `<foreach>` + `CAST`） |
| `mapper/OrderItemSourceMapper.java` | 36 | 子表：`EXISTS` 父单的业务日期 + `item_id` 游标 |
| `mapper/OrderItemTargetMapper.java` | 31 | 子表 MERGE |
| `mapper/MemberSourceMapper.java` | 30 | 会员表：`reg_date = ?` + `member_id` 游标 |
| `mapper/MemberTargetMapper.java` | 30 | 会员表 MERGE |
| `model/Order.java` / `OrderItem.java` / `Member.java` | 45 / 53 / 44 | 行对象，含业务日期 `LocalDate` |

### 运维 / 测试

| 文件 | 行数 | 职责 |
|---|---|---|
| `ops/OpsController.java` | 128 | `/ops/tasks` `/ops/cron` `/ops/run`；参数错误返回 400 |
| `test/AbstractKeysetSyncJobTest.java` | 135 | 分页循环、游标推进、空页终止、dry-run |
| `test/JobGraphTest.java` | 128 | 父先子后、三级链、循环/缺依赖/重复 id |
| `test/TaskPlannerTest.java` | 142 | 多任务分组、混源拒绝、未知任务/源拒绝 |
| `test/OrderSourceMapperTest.java` | 121 | 业务日期过滤、游标翻页、其他日期排除 |

---

## 3. 建议阅读顺序（约 35 分钟）

| 顺序 | 文件 | 时间 | 读完要能回答 |
|---|---|---|---|
| 1 | `application.yml` | 3 min | 有几个任务？各自什么 cron？连哪个源/目标？ |
| 2 | `job/OrdersSyncJob` + `OrderItemsSyncJob` | 6 min | 任务和表链在哪声明、`dependsOn` 怎么写 |
| 3 | `core/TaskPlanner` | 6 min | Job 怎么变成任务、哪些配置错误启动就报 |
| 4 | `core/TaskRunner` | 6 min | 目标日期怎么来、上游失败怎么跳下游 |
| 5 | `mapper/OrderItemSourceMapper` | 5 min | 子表依赖怎么用 `EXISTS` 表达 |
| 6 | `job/AbstractKeysetSyncJob` | 5 min | 事务边界、游标是什么、怎么推进 |
| 7 | `config/DynamicCronConfig` | 4 min | 每个任务的 cron 怎么做到可改 |

---

## 4. 我要改 X，该动哪里

### 4.1 加一张表（4 步）

1. `model/Xxx.java`（含业务日期字段，类型用 `LocalDate`）；
2. `mapper/XxxSourceMapper`（`WHERE biz_date = #{targetDate}` + 主键游标）和 `XxxTargetMapper`（MERGE）；
3. `job/XxxSyncJob`：写 `taskId()`、`id()`、`sourceName()`、`targetName()`；子表补 `dependsOn()`；
4. `config/MybatisConfig` 里 `cfg.addMapper(...)`。

### 4.2 加一个任务（2 步）

1. 建这个任务的 Job（`taskId` 用新名字）；
2. `application.yml` 的 `sync.tasks` 加一段 name / cron / enabled。

任务的源/目标由它包含的表决定，不用在任务里重复配。

### 4.3 常用改动对照

| 需求 | 改哪里 |
|---|---|
| 改某任务的执行时间 | `sync.tasks.<id>.cron`，或运行时 `POST /ops/cron` |
| 停掉某任务 | `sync.tasks.<id>.enabled: false`（重启生效） |
| 改默认同步哪一天 | `TaskRunner.run` 里的 `minusDays(1)`；补数用 `?date=` |
| 调整表先后顺序 | 子表的 `dependsOn()` |
| 子表筛选条件 | `XxxSourceMapper` 的 `WHERE EXISTS (...)` |
| 改同步字段 | `model/*` + 两个 Mapper 的列清单 |
| 加一个源/目标 | `sync.sources` / `sync.targets` 加一段，Job 里改名字 |
| 加失败告警 | `TaskRunner.run` 的 `failed` / `skipped` 分支 |
| 改读页大小 | `sync.read-page-size`（默认 2000） |
| 改写批大小 | `sync.write-batch-size`（默认 1000） |
| 改进度日志间隔 | `sync.progress-log-interval-seconds`（默认 30 秒，0 关闭） |

### 4.4 子表条件的三条准则

**⓪ 主键可以是数字，也可以是字符串（UUID）**

游标是 `Object[]`，SQL 里就是同一列做 `id > #{cursor} ORDER BY id`。
字符串主键按<b>字典序</b>翻页（"100" < "99"），不会漏数，但顺序不是数值序。
随机 UUID 要注意：同步过程中新插入的行，其主键可能小于当前游标，从而被跳过——
在业务日关闭之后跑批即可避免。

**① 依赖用 EXISTS 表达，不要搬主键到内存**

```sql
WHERE EXISTS (SELECT 1 FROM public.orders o
               WHERE o.order_id = i.order_id
                 AND o.order_date = #{targetDate})
```

**② 子表自己也有业务日期时，两个条件要 OR 起来**，否则"子表当天新增、父单是前几天的"会漏：

```sql
WHERE (i.biz_date = #{targetDate})
   OR EXISTS (SELECT 1 FROM public.orders o WHERE ... AND o.order_date = #{targetDate})
```

**③ 游标要能唯一定位一行**：用主键（`order_id` / `item_id` / `member_id`）。

---

## 5. 调试与验证

### 5.1 三步联调

本地默认用 **dev profile + H2 模拟**：源库 `MODE=PostgreSQL`（模拟高斯）、
目标库 `MODE=Oracle`（模拟 Oracle），`sync.demo-init: true` 会在启动时建表并灌好样例数据。

配置分三份：`application.yml`（公共）+ `application-dev.yml` + `application-prod.yml`。

```bash
# 开发（默认 dev）
mvn -s settings-central.xml spring-boot:run

# 生产（连接信息走环境变量）
SPRING_PROFILES_ACTIVE=prod java -jar target/gauss-oracle-sync-1.0.0.jar
# 想看真实 SQL：logging.level.com.example.sync.mapper: debug
curl -X POST 'http://127.0.0.1:18080/ops/run?task=order-migration'
curl -X POST 'http://127.0.0.1:18080/ops/run?task=order-migration&date=2026-11-16'
```

### 5.2 运维接口

| 接口 | 用途 |
|---|---|
| `GET /ops/tasks` | 任务清单：源/目标/表链/cron/是否启用 |
| `GET /ops/status` | 各任务最近一次执行结果 |
| `GET /ops/health` | 全部成功 200，否则 503（可直接接 HTTP 监控） |
| `GET /ops/cron` | 各任务当前 cron |
| `POST /ops/cron?task=&expr=` | 运行时改某个任务的 cron，落盘 `conf/cron-<task>.txt` |
| `POST /ops/run?task=&date=` | 立即执行 / 补数；不带 task 表示全部启用任务 |
| `GET /druid/index.html` | 连接池监控（默认仅本机） |

### 5.3 怎么判断跑对了

1. 启动日志里任务清单和表链顺序符合预期；
2. 单轮日志：`目标日期 2026-11-20 完成：成功 N / 失败 M / 跳过 K`；
3. 目标库行数 = 源库该业务日期的行数；
4. **同一天重复跑两次，目标库行数不变**（MERGE 幂等，最重要的验收点）。

---

## 5.4 为什么用 mybatis-spring（但不用 starter 自动配置）

`mybatis-spring-boot-starter` 的自动配置只认**一个** DataSource，本工程每个源/目标各一个池，
所以手工装配：

| 需要 | 用什么 |
|---|---|
| 每个库一个 `SqlSessionFactory` | `SqlSessionFactoryBean` |
| 查询 | `SqlSessionTemplate`（SIMPLE） |
| 批量写 | `SqlSessionTemplate`（BATCH） |
| 事务 | 每库一个 `DataSourceTransactionManager` → `TransactionTemplate` |

写路径：`TransactionTemplate` 里循环 `mergeOne` → `flushStatements()` → 事务提交；
异常整批回滚。读路径：`template.getMapper(...)`，不在事务里即自动提交。

> 为什么 BATCH 必须包事务：`SqlSessionTemplate` 在没有事务时每次调用都新开关一个会话，
> BATCH 攒的语句会丢。

## 6. 设计约定（为什么这么写）

| 约定 | 原因 |
|---|---|
| **按业务日期取数，不做时间窗** | 业务上"昨天的数据"由业务日期字段定义，比 `update_time` 区间更准确、更好对账 |
| **零状态** | 目标日期由时钟推导，不需要水位表；补数只要指定日期 |
| **任务隔离** | 每个任务自己的锁、失败统计；一个任务卡住不影响另一个 |
| **任务内按拓扑顺序** | Oracle 有外键时子表必须先有父记录；顺序写错启动即报错 |
| **上游失败 → 下游跳过** | 父表没写成功就写子表会产生孤儿明细 |
| **依赖用 EXISTS，不传主键** | 几百万行也不吃内存，依赖在 SQL 里可读可查 |
| **主键游标，不用 OFFSET** | 深分页越来越慢 |
| **按行 MERGE + JDBC batch** | 整页 UNION ALL 会让执行计划随行数膨胀，实测慢 2.7~11 倍 |
| **每页一个事务** | 避免大事务打满 undo、触发 ORA-01555 |
| **SQL 写死在代码** | 编译期可查、IDE 可跳转，没有运行时拼串 |

---

## 7. 术语表

| 术语 | 含义 |
|---|---|
| 任务 / task | 调度单元：一组表 + 自己的 cron / 源 / 目标 |
| 表链 / chain | 任务内按依赖排好序的多张表 |
| 上游 / 下游 | `dependsOn` 指向的是上游；被跳过的是下游 |
| 任务参数 / params | 任务级自由 Map，框架不解释，由 Job 决定怎么用 |
| targetDate | 约定俗成的参数名：本次同步哪一天的数据（T / T-1 / 2026-11-20） |
| 业务日期列 | 判断"某行属于哪一天"的列，如 `order_date` / `reg_date` |
| 游标 / cursor | 上一页最后一行的主键值 |
| dry-run | 只读不写，用来看行数和 SQL |
| 幂等 | 同一天跑多次，结果一样（靠 MERGE 实现） |

---

## 8. 常见问题

**Q：多个任务会互相影响吗？**
不会。锁、失败统计都是任务级的；连接池是共享的，但 `max-active-per-source` 会兜住并发。

**Q：某天漏跑了怎么补？**
`POST /ops/run?task=<id>&date=2026-11-19`。整链重跑，MERGE 保证不重复。

**Q：子表当天新增，但父单是前几天的，会漏吗？**
会，这是"按父单业务日期取子表"的固有语义。子表自己也有业务日期时，按 4.4 ② 把条件 OR 起来。

**Q：能不能在配置里加表？**
不能。表链和 SQL 是代码，任务只配调度参数。加表 = 加 4 个文件，换来编译期检查。

**Q：表和表不在同一个库怎么办？**
不支持跨库依赖（`TaskPlanner` 会拒绝任务内混源）。跨实例只能先落中间表再同步。

**Q：同步很慢从哪查？**
`/druid` 看单页耗时；确认表上有 `(业务日期, 主键)` 复合索引；再看 `batch-size`。
