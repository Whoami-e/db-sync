# gauss-oracle-sync

GaussDB → Oracle 的多任务定时同步。本地用 **H2 模拟**两个库，真实环境换成实际地址即可。

> 第一次接触？先看 [`docs/FLOW.md`](docs/FLOW.md)（启动与执行流程图），再看 [`docs/CODE-GUIDE.md`](docs/CODE-GUIDE.md)（每个文件干什么、阅读顺序、改哪里）。

技术栈：**JDK 8** / **Spring Boot 2.7.18** / **Druid 多数据源** / **MyBatis 3.5 + mybatis-spring 2.1**。

> 多数据源没有用 `mybatis-spring-boot-starter` 的自动配置（它只认一个 DataSource），
> 而是给每个库手工建一套 `SqlSessionFactoryBean` + `SqlSessionTemplate` + `TransactionTemplate`
> （见 `config/MybatisConfig.java`）。读走 SIMPLE 模板，写走 BATCH 模板并包在事务里
> （见 `core/Mybatis.java`），提交/回滚交给 Spring。

## 1. 核心语义：按任务参数取数

任务参数是**自由 Map**（`sync.tasks.<id>.params`），框架不解释键的含义，原样交给 Job。
当前三个 Job 约定用 `targetDate` 表示"取哪天的数据"：

```yaml
tasks:
  order-migration:
    params:
      targetDate: "T-1"        # 昨天
  member-sync:
    params:
      targetDate: "T"          # 另一个任务取当天
```

日期写法支持：`2026-11-20`（固定）、`T`（今天）、`T-1` / `T-3`（相对今天）、`yesterday`。

SQL 按业务日期字段取数：

```sql
-- 父表
SELECT ... FROM public.orders WHERE order_date = #{targetDate}

-- 子表（依赖父表）：明细没有日期列，用 EXISTS 判断父单是否属于目标日期
SELECT ... FROM public.order_item i
 WHERE EXISTS (SELECT 1 FROM public.orders o
                WHERE o.order_id = i.order_id AND o.order_date = #{targetDate})
```

- **每个任务口径可以不同**：A 任务 T-1、B 任务 T、C 任务 T-3，互不影响；
- **补数**：`POST /ops/run?task=xxx&date=2026-11-20`，会覆盖该任务的 `targetDate`；
- 分页用**主键游标**：`WHERE order_date = ? AND id > ? ORDER BY id LIMIT ?`，不用 offset；
- 同一天重复跑幂等（目标端 MERGE）。

`params` 里也可以放非日期参数（如 `batchSize`、`tableName`），由 Job 自己用
`TaskParams.intVal(...)` / `TaskParams.str(...)` 读取。

## 2. 三层概念

```
源/目标（连接池）  →  任务（调度单元）  →  表链（按依赖排序的表）
```

- **任务之间完全隔离**：各自的 cron、锁、失败统计；
- **任务内部**按 `dependsOn` 拓扑排序，上游失败则下游跳过；
- **表链和 SQL 写在代码里**，任务只配调度参数。

| 文件 | 作用 |
|---|---|
| `model/Order.java` | 行对象，字段与查询列一一对应 |
| `mapper/OrderSourceMapper.java` | 源端固定 SQL（业务日期 + 主键游标） |
| `mapper/OrderTargetMapper.java` | 目标端固定 MERGE（`<foreach>` 整页） |
| `job/OrdersSyncJob.java` | 声明 `taskId` / 源 / 目标 / `dependsOn` |

### 加一张表（4 步）

1. 建 `model/Xxx.java`；
2. 建两个 Mapper：`WHERE biz_date = #{targetDate}` + `MERGE`；
3. 建 `job/XxxSyncJob`：写 `taskId()`、`id()`、`sourceName()`、`targetName()`，子表补 `dependsOn()`；
4. 在 `config/MybatisConfig.factory()` 里 `cfg.addMapper(...)`。

### 加一个任务（2 步）

1. 建这个任务的 Job（`taskId` 用新名字）；
2. `sync.tasks` 加一段：

```yaml
tasks:
  my-new-task:
    name: 我的新任务
    cron: "0 0 3 * * ?"
    enabled: true
```

配置写错（任务未定义、任务没有表、任务内混源、依赖循环）**启动即失败**。

## 3. 本地开发（dev profile，H2 模拟高斯与 Oracle）

| 角色 | 实际连的库 | 说明 |
|---|---|---|
| 源库（模拟**高斯数据库**） | `jdbc:h2:mem:gauss;MODE=PostgreSQL` | H2 的 PostgreSQL 兼容模式 |
| 目标库（模拟 **Oracle**） | `jdbc:h2:mem:oracle;MODE=Oracle` | H2 的 Oracle 兼容模式，`MERGE ... FROM DUAL` 可用 |

`sync.demo-init: true` 时启动自动建表并灌样例数据（业务日期都相对"昨天"）：

| 源表 | 目标日期（昨天） | 其他日期（验证过滤） |
|---|---|---|
| `public.orders` | id 1/2/3 | id 9（5 天前） |
| `public.order_item` | 11/12/21 | 99（父单在 5 天前） |
| `public.member` | 101/102 | 999（5 天前） |

```bash
curl -X POST 'http://127.0.0.1:18080/ops/run?task=order-migration'        # 3 单 + 3 明细
curl -X POST 'http://127.0.0.1:18080/ops/run?task=member-sync'            # 2 会员
curl -X POST 'http://127.0.0.1:18080/ops/run?task=order-migration&date=2026-11-16'   # 补 5 天前
```

### 切到真实库（不同服务器）

只改 `application.yml` 三处，**代码不动**：

1. `sync.sources.gauss` 换成注释里的 `org.postgresql.Driver` + 高斯地址；
2. `sync.targets.oracle` 换成 `oracle.jdbc.OracleDriver` + Oracle 地址；
3. `sync.demo-init` 改成 `false`（必须）。

> 目标端 MERGE 用的是 `CAST(#{...} AS NUMBER(19))`。这是为了兼容 H2 的 Oracle 模式
> （H2 会把 `? AS COL` 误解析成 `CAST(? AS COL)`），**在真实 Oracle 上同样合法**。

## 4. 快速开始

配置分三份：

| 文件 | 内容 |
|---|---|
| `application.yml` | 公共项（应用名、端口、cron-store、重试/超时默认值），`spring.profiles.active: dev` |
| `application-dev.yml` | H2 双库模拟、`demo-init: true`、小批量、debug 日志 |
| `application-prod.yml` | 真实高斯/Oracle（环境变量）、`demo-init: false`、生产池参数、文件日志 |

```bash
# 开发：默认就是 dev
mvn -s settings-central.xml spring-boot:run

# 生产：连接信息直接写在 application-prod.yml 里（不需要环境变量）
java -jar target/gauss-oracle-sync-1.0.0.jar --spring.profiles.active=prod

# 看任务清单 / 状态 / 健康
curl http://127.0.0.1:18080/ops/tasks
curl http://127.0.0.1:18080/ops/status
curl -i http://127.0.0.1:18080/ops/health     # 200 / 503
```

> 生产配置里直接填真实 URL/账号，密码填对应库的密文。**密码为空会启动失败**，
> 避免拿空密码去连库。

> Maven 全局配置里的私有 mirror 不可达，仓库根目录的 `settings-central.xml`
> 把 `central` 直连 Maven Central，用 `-s settings-central.xml` 即可。

## 5. 运行时改 cron

```bash
curl http://127.0.0.1:18080/ops/cron
curl -X POST 'http://127.0.0.1:18080/ops/cron?task=member-sync&expr=0%2050%202%20*%20*%20%3F'
```

改动写入 `conf/cron-<task>.txt`，重启后仍生效。

## 6. 补数

```bash
curl -X POST 'http://127.0.0.1:18080/ops/run?task=order-migration&date=2026-11-19'
```

同一任务有并发保护：上一轮没结束，本轮跳过并打 WARN。整链重跑是安全的。

## 7. 运维：状态、重试、超时（不建表、不发邮件）

没有短信/邮件通道，所以"告警"用**可轮询的状态** + **自动重试**来兜：

| 能力 | 说明 |
|---|---|
| `GET /ops/health` | 全部启用任务最近一次都成功 → **200**；任一失败/超时/超过 26h 没成功 → **503**。任何 HTTP 监控、浏览器、curl 都能判断 |
| `GET /ops/status` | 每个任务最近一次：状态（SUCCESS/PARTIAL/FAILED/TIMEOUT/NEVER）、目标日期、第几次尝试、行数、错误摘要 |
| 失败自动重试 | 默认失败后 5 分钟重试，最多 3 次（含首次）；重试仍失败就停在 FAILED 状态 |
| 任务级超时 | 默认 120 分钟，到点停止后续表并释放锁，避免"卡死导致之后每天都被调度跳过" |
| 进度日志 | **INFO 级**每 30 秒输出一条：当前表已迁移行数 / 页数 / 耗时 / 速度 / 游标。长时间迁移不用干等，`grep 进行中` 就能看进度；间隔由 `progress-log-interval-seconds` 调整，0 关闭 |
| 执行记录 | `conf/runs/<taskId>/<yyyy-MM-dd>.ndjson`，一行一次尝试，保留 30 天，自动清理 |

```bash
curl http://127.0.0.1:18080/ops/health    # 200 / 503
curl http://127.0.0.1:18080/ops/status    # 最近一次执行详情
```

> 没有推送渠道时，"告警"只能是"可被检查的状态"。真正兜底的是**重试 + 幂等补数**：
> 每天一次的任务，偶发失败靠重试自愈；超过重试上限的，第二天人工看一眼 `/ops/health` 或补数即可。

## 8. 数据库密码加密（Druid RSA）

密码不落明文。用 Druid 的 RSA 方案：**私钥加密（离线）、公钥解密（启动时）**，
所以配置文件里只放**公钥 + 密文**，私钥不用上服务器。

**每个库各用一对密钥**：高斯的公钥解不了 Oracle 的密文，反之亦然。配错会在启动时报错。

### 8.1 生成密钥与密文

```bash
java -cp target/gauss-oracle-sync-1.0.0.jar \
     -Dloader.main=com.example.sync.tools.PasswordTool \
     org.springframework.boot.loader.PropertiesLauncher '你的明文密码'
```

输出示例：

```
明文  : secret
公钥  : MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCiQU/3...
密文  : D9UYpuDnr9OoHKH+DCVfGcAQX9AhxAKaC8SmxhLdNzbi...
私钥  : MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSj...   (不要入库)
```

### 8.2 配置（每个库一份）

高斯和 Oracle **各跑一次工具**，把各自的公钥/密文填到各自节点下：

```yaml
sync:
  sources:
    gauss:
      url: jdbc:postgresql://10.0.0.11:5432/biz?currentSchema=public
      username: sync_ro
      password-public-key: "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCiQU/3..."  # 高斯自己的公钥
      password: "D9UYpuDnr9OoHKH+DCVfGcAQX9AhxAKaC8SmxhLdNzbi..."               # 高斯自己的密文

  targets:
    oracle:
      url: jdbc:oracle:thin:@10.0.0.21:1521/ORCLPDB1
      username: sync_rw
      password-public-key: "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDx..."       # Oracle 自己的公钥
      password: "AbC123..."                                                      # Oracle 自己的密文
```

- `password-public-key` 留空 = 该库密码按明文处理（仅本地开发）；
- 非 H2 库密码为空会**启动失败**，防止忘了填；
- 公钥可以入库，私钥不要入库。

### 8.3 行为与排错

| 情况 | 结果 |
|---|---|
| 该库公钥为空 | 该库密码按明文使用（dev 默认） |
| 该库公钥非空 + 密文正确 | 正常启动 |
| 该库公钥非空 + 密文由别的私钥加密（比如拿 Oracle 的密文填到高斯） | **启动失败**：`配置项 sync.sources.gauss.password 解密失败` |
| 非 H2 库密码为空 | **启动失败**：`... 为空：非 H2 数据库必须配置密码` |

### 8.4 安全边界（实话）

- 公钥放配置、密文入库/环境变量，**能防住"配置文件或仓库泄露"**；
- 但拿到服务器上进程内存的人仍能拿到明文——这层是**防止明文扩散**，不是密码保险箱；
- RSA 1024 位最多加密约 117 字节，密码够用；密码特别长时把 `PasswordTool.KEY_SIZE` 调到 2048。

## 9. 关键约束

| 项 | 约束 |
|---|---|
| 取数条件 | 必须有一个业务日期列（如 `order_date` / `reg_date`），`WHERE 该列 = 目标日期` |
| 一个任务 | 只能有一个源、一个目标；混用启动即报错 |
| 跨库依赖 | 不支持（任务内混源会被拒绝） |
| 游标 | 单主键，数字或**字符串（UUID）都支持**；复合主键需改写 `fetchPage` 的游标参数 |
| 索引 | 业务日期列 + 主键要有复合索引，例如 `(order_date, order_id)` |
| UUID 主键 | 按字典序翻页；随机 UUID 在**同步期间新增的行可能落在游标之前而被跳过**，建议在业务日关闭后跑，或跑完补一次 |
| 大字段 | 未做 LOB 处理，`TEXT/BLOB/BYTEA` 需自行扩展类型处理器 |
| 目标列名 | 统一大写、不加引号；避开 Oracle 保留字 |
| 目标表 | 需提前建好，本工程不做 DDL 同步 |
| 空串 | Oracle 里 `''` 就是 `NULL`，`NOT NULL` 列会报 `ORA-01400` |
| 读页大小 | `read-page-size`：一次从源库读多少行，默认 2000 |
| 写批大小 | `write-batch-size`：每批提交多少行，默认 1000 |
| 进度日志间隔 | `progress-log-interval-seconds`：迁移中每多少秒打一条 INFO 进度，默认 30，0 关闭 |

## 10. 性能与调优

写入是**按行 MERGE + BATCH 攒批**，不是"一条 SQL UNION ALL 整页"（后者执行计划随行数膨胀，反而更慢）。
同一 MyBatis 环境、H2 Oracle 模式、2 万行、已预热，实测：

| 写法 | 批大小 | 插入(行/秒) | 更新(行/秒) |
|---|---|---|---|
| **按行 MERGE + BATCH（当前）** | 500 | 67,796 | 80,000 |
| 整页 MERGE + UNION ALL（旧） | 500 | 25,284 | 46,511 |
| **按行 MERGE + BATCH（当前）** | 1000 | **101,522** | **98,522** |
| 整页 MERGE + UNION ALL（旧） | 1000 | 8,745 | 31,847 |

> H2 只反映相对量级，真实 Oracle 需要你在目标库上实测。

读取（单线程游标分页，20 万行 H2 实测）：

| 页大小 | 行/秒 |
|---|---|
| 500 | 23,285 |
| 2000（默认） | 93,153 |
| 10000 | 446,428 |

调优顺序：

1. 源表建 `(业务日期, 主键)` 复合索引；
2. `read-page-size` 调到 2000~5000（减少网络往返）；
3. `write-batch-size` 1000 左右（再大受 Oracle JDBC 默认 batch 值影响，收益递减）；
4. 单表上千万时，考虑按主键区间切片并行（当前是单线程）；
5. 初次全量可改成纯 `INSERT`（目标表空时 MERGE 的查找是白做的）。

## 11. 常见报错对照

| 报错 | 原因 |
|---|---|
| `任务 xxx 没有任何表` | Job 的 `taskId` 写错，或任务配了但没建 Job |
| `任务内混用了不同源/目标` | 一个任务里的表 `sourceName()` / `targetName()` 不一致 |
| `ORA-01400` | 源端空串写入 Oracle 变 NULL，目标列 NOT NULL |
| `ORA-12899` | 目标 VARCHAR2 按字节算，长度不够；改 `VARCHAR2(n CHAR)` |
| `ORA-01438` | NUMBER 精度不足（如源 `BIGINT UNSIGNED` 需 `NUMBER(20)`） |
| `ORA-17004` | 绑参类型不匹配；已设 `jdbcTypeForNull=NULL` 规避常见情况 |
| 绑定变量超限 | 调小 `batch-size` |

## 12. 换成华为官方驱动

`pom.xml` 里把 postgresql 依赖换成 `gaussdbjdbc.jar`，`sources.*.driver` 改成
`com.huawei.gaussdb.jdbc.Driver`，URL 前缀改 `jdbc:gaussdb://`。

## 13. 部署与启停脚本

### 13.1 目录布局

```
/opt/gauss-oracle-sync/
├── gauss-oracle-sync-1.0.0.jar     # 打包产物，从 target/ 拷过来
├── bin/                            # 启停脚本
│   ├── setenv.sh                   # 公共变量（JVM 参数、profile、端口）
│   ├── startup.sh
│   ├── shutdown.sh
│   ├── restart.sh
│   └── status.sh
├── conf/                           # 外部配置（覆盖 jar 内的同名配置）
│   └── application-prod.yml        # 可选：改了不用重新打包
├── logs/                           # console.log（logback 的 sync.log 也在这）
└── run/                            # pid 文件
```

### 13.2 常用命令

```bash
./bin/startup.sh     # 启动（已在跑会直接退出）
./bin/shutdown.sh    # 停止：SIGTERM → 最多等 60s → SIGKILL
./bin/restart.sh     # 重启
./bin/status.sh      # 进程 + /ops/health + /ops/status
```

`status.sh` 的退出码可以直接给监控用：

| 退出码 | 含义 |
|---|---|
| 0 | 运行中且 `/ops/health` = 200 |
| 1 | 未运行 |
| 2 | 运行中但 `/ops/health` = 503 |

### 13.3 可调参数

改 `bin/setenv.sh`，或启动前 export：

| 变量 | 默认 | 说明 |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` | 本地想跑 dev 就设成 `dev` |
| `APP_PORT` | 用 yml 里的 18080 | 覆盖端口 |
| `JAVA_HOME` | 自动探测 | 生产建议显式指向 JDK 8 |
| `JAVA_OPTS` | `-Xms1g -Xmx1g -XX:+UseG1GC …` | 含 `-Duser.timezone=Asia/Shanghai`（**必须**，否则目标日期会错 8 小时） |
| `APP_JAR` | 自动找根目录或 target/ | 指定 jar 路径 |

### 13.4 用 systemd 托管（二选一）

不想用脚本的话：

```bash
sudo cp deploy/gauss-oracle-sync.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now gauss-oracle-sync
sudo systemctl status gauss-oracle-sync
```

同时配日志清理：

```bash
sudo cp deploy/logrotate.conf /etc/logrotate.d/gauss-oracle-sync
```

### 13.5 两个已知行为

1. **停止不会等正在跑的同步任务**。进程退出时当前批次的事务会回滚；重启后用
   `curl -X POST 'http://127.0.0.1:18080/ops/run?task=xxx&date=yyyy-MM-dd'` 补数即可（MERGE 幂等）。
2. **重启后 `/ops/status` 的"最近一次"会变成 NEVER**，直到下一次执行——因为最近一次结果缓存在内存里。
   磁盘上的执行记录仍在（`conf/runs/`），只是接口不读历史。此时 `/ops/health` 会报 503，
   属于"重启后的正常现象"，不必当成故障；下一次调度成功后自动恢复 200。

## 14. Oracle → 高斯 演示（不使用 MERGE）

工程里内置了一个反向任务 `oracle-to-gauss`，用来演示"目标库不支持 MERGE 时怎么写"。

### 14.1 跑起来

```bash
mvn -s settings-central.xml spring-boot:run
curl -X POST 'http://127.0.0.1:18080/ops/run?task=oracle-to-gauss'
curl http://127.0.0.1:18080/ops/status
```

dev 环境用两个 H2 库模拟：

| 角色 | 模拟 | 表 |
|---|---|---|
| 源 | H2 Oracle 模式 | `ORD_SRC.ORDERS` |
| 目标 | H2 PostgreSQL 模式 | `public.orders` |

### 14.2 源端 SQL：Oracle 没有 LIMIT

```sql
-- Oracle 12c+
ORDER BY order_id FETCH FIRST #{limit} ROWS ONLY

-- Oracle 11g（不支持 FETCH FIRST）
SELECT * FROM (
  SELECT ... FROM ORD_SRC.ORDERS
   WHERE order_date = #{targetDate} AND order_id > #{cursorId}
   ORDER BY order_id
) WHERE ROWNUM <= #{limit}
```

见 `mapper/OracleOrderSourceMapper.java`。

### 14.3 目标端 SQL：三种写法

| 写法 | 适用 | 说明 |
|---|---|---|
| `UPDATE` + `INSERT ... WHERE NOT EXISTS` | **任何 PG 系** | demo 用的这个，标准 SQL |
| `INSERT ... ON CONFLICT (pk) DO UPDATE` | PG 9.5+ / 支持该语法的高斯 | 一条语句，性能更好 |
| `INSERT ... ON DUPLICATE KEY UPDATE` | MySQL 兼容模式 | `VALUES(col)` 语义 |

demo 的写法：

```sql
UPDATE public.orders
   SET order_no = #{r.orderNo}, amount = #{r.amount}, order_date = #{r.orderDate}
 WHERE order_id = #{r.orderId};

INSERT INTO public.orders (order_id, order_no, amount, order_date)
SELECT #{r.orderId}, #{r.orderNo}, #{r.amount}, #{r.orderDate}
 WHERE NOT EXISTS (SELECT 1 FROM public.orders WHERE order_id = #{r.orderId});
```

**注意两点**：

1. BATCH 执行器下 `updateOne` 的返回值不可靠（MyBatis 返回固定哨兵值），
   所以不能"更新影响 0 行才插入"，必须两条都发；
2. **按语句分组调用**：一批里先全部 `updateOne`，再全部 `insertIfAbsent`。
   不要逐行交替（update、insert、update、insert…），否则 MyBatis 每换一次语句就新开一个 batch，
   N 行会变成 2N 个只有 1 行的 batch，批处理完全失效。

见 `mapper/GaussOrderTargetMapper.java`，其中也写了 `ON CONFLICT` 的替代版本。

### 14.4 生产怎么接

`application-prod.yml` 里默认没有这两个库（避免启动时校验失败）。要启用：

```yaml
sync:
  sources:
    oracle:
      dialect: oracle
      driver: oracle.jdbc.OracleDriver
      url: jdbc:oracle:thin:@//10.0.0.31:1521/ORCLPDB1
      username: sync_ro
      password: "..."
  targets:
    gauss:
      dialect: gauss
      driver: org.postgresql.Driver
      url: jdbc:postgresql://10.0.0.41:5432/biz?currentSchema=public
      username: sync_rw
      password: "..."
  tasks:
    oracle-to-gauss:
      name: Oracle 到高斯
      cron: "0 30 3 * * ?"
      enabled: true
      params:
        targetDate: "T-1"
```

`dialect` 只影响心跳 SQL（Oracle 用 `SELECT 1 FROM DUAL`）和 demo 初始化，不影响同步逻辑。

### 14.5 新增文件

| 文件 | 作用 |
|---|---|
| `mapper/OracleOrderSourceMapper.java` | 源端：`FETCH FIRST` 翻页 |
| `mapper/GaussOrderTargetMapper.java` | 目标端：`UPDATE` + `INSERT ... NOT EXISTS` |
| `job/OracleToGaussOrdersJob.java` | 任务 `oracle-to-gauss` 的同步单元 |
| `test/OracleToGaussSyncTest.java` | 集成测试：翻页、更新分支、插入分支、幂等 |

## 15. 运维控制台

内置一个纯静态控制台，不需要前端构建、不需要额外依赖。

### 15.1 地址

```
http://服务器:18080/console
```

（`/console` 会 302 到 `/console/index.html`；根路径 `/` 也会跳过去。）

### 15.2 功能

| 区域 | 内容 |
|---|---|
| 任务表 | 任务名、源→目标、状态徽标、最近执行时间、行数、耗时、cron、**下次触发时间** |
| 操作 | 立即执行、查看记录、改 cron（弹窗输入，保存即生效并落盘） |
| 手动触发 | 选任务 + 动态添加参数（键值对）+ 快捷 targetDate（昨天/今天/T-3） |
| 执行记录 | 按任务过滤、最近 N 条；显示状态、行数、耗时、成功/失败/跳过表数、参数、错误 |
| 健康 | 顶部徽标直接显示 `/ops/health` 的 200/503，30 秒自动刷新 |

### 15.3 依赖的接口

| 接口 | 用途 |
|---|---|
| `GET /ops/tasks` | 任务、表链、cron、`nextFireTime`、params |
| `GET /ops/status` | 每个任务最近一次结果 |
| `GET /ops/health` | 健康状态（200/503） |
| `GET /ops/history?task=&limit=` | 执行记录（读 `conf/runs/*.ndjson`） |
| `POST /ops/run` | 手动触发，除 task 外的参数都作为任务参数 |
| `POST /ops/cron` | 修改 cron |

### 15.4 安全

控制台和 `/ops/*` **没有鉴权**，默认只监听 `127.0.0.1`。

- 自己用：SSH 隧道（`ssh -L 18080:127.0.0.1:18080 user@server`）后访问；
- 给一两个人用：把 `server.address` 改成内网 IP，并用防火墙限制来源；
- 不要直接暴露到公网。

页面代码在 `src/main/resources/static/console/index.html`，单文件（HTML+CSS+JS 内嵌），改完重新打包即可，不用重启也能刷新看到（静态资源）。
