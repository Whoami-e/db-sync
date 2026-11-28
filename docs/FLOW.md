# 运行流程图

> 两个阶段：**启动装配**（只做一次）和 **一次同步执行**（每次 cron 触发）。
> 图中所有类都在 `src/main/java/com/example/sync/` 下。

---

## 1. 启动装配

```mermaid
flowchart TD
    A["SyncApplication 启动"] --> B["绑定 SyncProperties<br/>application.yml: sources / targets / tasks"]
    B --> C["DataSources<br/>建 Druid 池：gauss(源) / oracle(目标)<br/>initialSize=0，启动不建物理连接"]
    C --> D["MybatisConfig<br/>每个源/目标一个 SqlSessionFactory<br/>MybatisSqlSessionFactoryBuilder"]
    D --> E["各 SyncJob 构造<br/>从 SqlTemplates 取自己的 factory"]
    E --> F["TaskPlanner<br/>Job 按 taskId 分组 → 校验 → 拓扑排序"]
    F --> G{"校验通过?"}
    G -->|"否"| X["启动失败<br/>任务未定义 / 没表 / 混源 / 依赖环"]
    G -->|"是"| H["TaskRunner<br/>打印任务清单与表链"]
    H --> I["DynamicCronConfig<br/>为每个启用任务注册 Trigger<br/>cron 可运行时改并落盘 conf/"]
    I --> J["DemoDataInitializer<br/>仅 demo-init=true 且是 H2 时<br/>建表 + 灌样例数据"]
    J --> K["Started SyncApplication"]

    style X fill:#ffe0e0,stroke:#d33
    style K fill:#e0f5e0,stroke:#2a2
```

**要点**

- 校验全部发生在启动期，配置写错不会等到半夜跑的时候才炸；
- `initialSize=0` 保证某个库连不上也不阻塞启动；
- 任务清单和表链顺序会打进日志，这是确认装配是否正确的地方。

---

## 2. 一次同步执行

```mermaid
flowchart TD
    T["Cron Trigger / POST /ops/run"] --> R["TaskRunner.run(taskId, date?)"]
    R --> D1["参数 = 任务 params + 本次覆盖"]
    D1 --> L{"任务锁<br/>上一轮还在跑?"}
    L -->|"是"| SKIP1["本轮跳过，打 WARN"]
    L -->|"否"| N["取表链中的下一张表（拓扑序）"]

    N --> D2{"还有表?"}
    D2 -->|"没有"| SUM["汇总：成功 / 失败 / 跳过 / 总行数"]
    D2 -->|"有"| D3{"上游失败或被跳过?"}
    D3 -->|"是"| SK2["本表记 SKIPPED<br/>下游继续按依赖判断"]
    SK2 --> N
    D3 -->|"否"| S["job.sync(targetDate)"]

    S --> P1["fetchPage(targetDate, cursor, readPageSize)<br/>Mybatis.read → 自动提交会话"]
    P1 --> P2{"有数据?"}
    P2 -->|"空"| DONE1["该表结束"]
    P2 -->|"有"| P3["按 writeBatchSize 切批"]

    P3 --> P4["Mybatis.write<br/>BATCH 会话"]
    P4 --> P5["for row: mapper.mergeOne(row)"]
    P5 --> P6["flushStatements → commit<br/>异常则 rollback"]
    P6 --> P7{"本页读完?"}
    P7 -->|"还有批"| P3
    P7 -->|"读完且满页"| P8["游标 = 本页最后一行主键"]
    P8 --> P1
    P7 -->|"读完且不满页"| DONE1

    DONE1 --> LOG["日志：N 行 / M 页 / 耗时 / 吞吐"]
    LOG --> N
    SUM --> UNLOCK["释放任务锁"]

    style SKIP1 fill:#fff4e0,stroke:#d90
    style SK2 fill:#fff4e0,stroke:#d90
    style UNLOCK fill:#e0f5e0,stroke:#2a2
```

**要点**

- **任务之间互不影响**：各自的任务锁、参数、失败统计；
- **任务内按依赖顺序**：上游失败，下游标记 `SKIPPED`，不会写出孤儿明细；
- **分页用主键游标**：`WHERE biz_date = ? AND id > ? ORDER BY id LIMIT ?`，不用 offset；
- **长任务有进度日志**：每 `progress-log-interval-seconds` 秒（默认 30）打一条 INFO，
  内容是已迁移行数 / 页数 / 耗时 / 速度 / 游标；
- **写入按行 MERGE + BATCH**：一批一次 `flushStatements + commit`，事务边界就是"一批"；
- 同一天重复跑幂等，因为目标端是 `MERGE`。

---

## 3. 三类对象的关系

```mermaid
flowchart LR
    subgraph CONN["连接池"]
        S1["sources.gauss<br/>Druid 池"]
        T1["targets.oracle<br/>Druid 池"]
    end

    subgraph TASKS["任务（调度单元）"]
        TASK1["task: order-migration<br/>cron 02:15"]
        TASK2["task: member-sync<br/>cron 02:45"]
    end

    subgraph CHAIN["表链（按依赖排序）"]
        J1["OrdersSyncJob<br/>taskId=order-migration"]
        J2["OrderItemsSyncJob<br/>taskId=order-migration<br/>dependsOn=[orders]"]
        J3["MemberSyncJob<br/>taskId=member-sync"]
    end

    subgraph SQLS["SQL 层"]
        M1["OrderSourceMapper<br/>OrderTargetMapper"]
        M2["OrderItemSourceMapper<br/>OrderItemTargetMapper"]
        M3["MemberSourceMapper<br/>MemberTargetMapper"]
    end

    TASK1 --> J1
    TASK1 --> J2
    TASK2 --> J3
    J1 --> M1
    J2 --> M2
    J3 --> M3
    M1 --> S1
    M1 --> T1
    M2 --> S1
    M2 --> T1
    M3 --> S1
    M3 --> T1
```

**新增一张表** = 加 `model` + 两个 `mapper` + 一个 `job`（声明 `taskId` 和 `dependsOn`），再到 `MybatisConfig` 注册 Mapper。
**新增一个任务** = 建它的 Job，在 `sync.tasks` 加一段 cron/enabled。
