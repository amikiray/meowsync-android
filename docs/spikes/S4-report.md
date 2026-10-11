# S4 报告：DI/DB 探针（iOS Phase 0）

- **规格源**：`docs/IOS-ADAPTATION-SPEC.md` §6 Phase 0 S4（验收口径逐字：「Koin（或 kotlin-inject）在 iosMain 装配最小图；Room KMP 六表建库 | 编译过、DbCallback 建表成功」+ 执行手册补充「含 cookie 同步读取语义验证（Keychain 不得引入异步到请求构造路径）」）
- **日期**：2026-10-12 ｜ **执行**：子代理（机械执行，无产品代码改动）
- **产物**：`spikes/di-db/` 独立自包含 KMP 工程（自带 settings.gradle.kts + LF 化 gradlew，不入根工程）
- **证据平台标注**：`iOS实测` = iPhone 17 Simulator iOS 26.3.1 (23D8133) 设备 UDID `AF2D4AAD-2788-41BE-83B0-C5DBBD420991`（`xcrun simctl create` 自建、跑完即删）内 `simctl spawn` 运行的 iosSimulatorArm64 二进制；`macOS实测` = macosArm64 原生可执行本机直跑

## 0. 定案结论（先行）

| 验收项 | 结果 | 证据 |
|---|---|---|
| darwin 双 target 编译过 | **过** | `compileKotlinIosSimulatorArm64` + `compileKotlinIosArm64` BUILD SUCCESSFUL（macosArm64 同编过） |
| Room KMP 六表建库 | **过** | iOS实测+macOS实测：`DbCallback.onCreate` 回调触发，sqlite_master 列齐六表 + room_master_table；六表 DDL 原文逐字段对齐 Android Entities.kt；BundledSQLiteDriver 独立旁证 |
| Koin iosMain 最小图 | **过** | `single` 同实例（`===`）、`scope(named)` 内 `scoped` 跨 scope 异实例且共享 singleton repo、同 scope 重取同实例、scope close 正常——接口→实现→消费点闭环 |
| cookie 同步读语义 | **过** | `SessionStore.load(): String?` 非 suspend 无回调签名；`ApiHeaders.cookieHeader()` 在 main 线程同步返回 `ms_session=<已存值>`；NSUserDefaults 写后同线程读回非空（iOS实测+macOS实测一致） |
| Keychain 行 | 环境受限 | `SecItemAdd/CopyMatching/Delete` 均同步返回 OSStatus（无回调），但值取不到：iOS simctl spawn -34018（errSecMissingEntitlement，无 app 容器 entitlements）、macOS CLI -25308（errSecInteractionRequired）。**不影响结论**——同步性已由返回即得证实，值面由 NSUserDefaults 覆盖 |
| 总判定 | **过** | 规格行两项 + 手册补充项全绿 |

## 1. 版本基线（全记录）

| 件 | 版本 | 备注 |
|---|---|---|
| Kotlin | 2.3.21 | 仓基线同值（S0 定档） |
| KSP | 2.3.12 | 仓基线同值 |
| Room | androidx.room **2.7.2** | 与 Android 侧 `libs.versions.toml` 精确同版 |
| androidx.sqlite:sqlite-bundled | **2.5.2** | Room 2.7.2 runtime POM 传递 `sqlite-framework:2.5.1`，bundled 取同 minor 最新 patch |
| Koin | io.insert-koin:koin-core **4.2.2** | mavenCentral latest stable（metadata 时间戳 20260615） |
| kotlinx-coroutines-core | 1.11.0 | 与 S1 spike 同值 |
| Gradle | 8.14.3 | wrapper 副本自 cmp-smoke（distributionUrl 原文） |
| JDK | Homebrew openjdk@17 (17.0.20.1) | `org.gradle.java.home` 定档 |
| 宿主 | macOS 15.8.1 / Mac mini M4 / Xcode 26.3 (17C529) / iOS 26.3 sim runtime | |

## 2. 工程形态

```
spikes/di-db/
├── settings.gradle.kts        # 自包含，rootProject.name="di-db"，include(":probe")
├── build.gradle.kts           # apply false 三插件（KMP/KSP/Room）
├── gradle.properties          # org.gradle.java.home=/opt/homebrew/opt/openjdk@17
├── gradle/libs.versions.toml  # 版本目录（上表）
├── gradlew + gradle/wrapper/  # cmp-smoke 同副本（LF 化）
├── .gitignore                 # !gradle/wrapper/gradle-wrapper.jar（根 *.jar 吞 jar 的修法）
└── probe/
    ├── build.gradle.kts       # iosArm64+iosSimulatorArm64+macosArm64；executable×2
    │                          # ksp<Target>×3 挂 room-compiler；room.generateKotlin=true
    │                          # entryPoint=meow.meowsync.didb.main
    └── src/
        ├── commonMain/kotlin/meow/meowsync/didb/
        │   ├── Entities.kt       # 六 @Entity——表名/主键/字段/@ColumnInfo 逐字对齐 app 侧
        │   ├── Daos.kt           # 六表最小 DAO（upsert/byKey/clear）+ SchemaProbeDao(sqlite_master)
        │   ├── AppDatabase.kt    # @Database(version=2) + @ConstructedBy + expect Constructor
        │   ├── SessionStore.kt   # 同步读接口 + ApiHeaders 消费点 + repo/scope 类
        │   ├── DiGraph.kt        # Koin module：single×4 + scope(named("syncRound")){scoped}
        │   └── Probe.kt          # runProbe() 三段取证编排
        └── appleMain/kotlin/meow/meowsync/didb/
            └── Platform.kt       # actual×4 + NSUserDefaults/Keychain 两实现 + main()
```

- 默认层级模板自动给 `appleMain`（iosArm64/iosSimulatorArm64/macosArm64 共同父集）——平台实现一份写尽。
- Room KMP 装配 = 官方形态：`androidx.room` Gradle 插件 + `ksp<Target>` 逐 target 挂 room-compiler + `@ConstructedBy`/`expect object AppDatabaseConstructor` + `Room.databaseBuilder<T>(name=)` + `BundledSQLiteDriver`。三 target 各生成 `AppDatabaseConstructor.kt` actual（`build/generated/ksp/<target>/...` 可查）。

## 3. 验证命令与原始输出

### 3.1 darwin 双 target 编译（验收①）

```
$ ./gradlew :probe:compileKotlinIosSimulatorArm64 :probe:compileKotlinIosArm64 --console=plain
> Task :probe:kspKotlinIosSimulatorArm64 UP-TO-DATE
> Task :probe:kspKotlinIosArm64 UP-TO-DATE
> Task :probe:copyRoomSchemas NO-SOURCE
> Task :probe:compileKotlinIosSimulatorArm64 UP-TO-DATE
> Task :probe:compileKotlinIosArm64 UP-TO-DATE

BUILD SUCCESSFUL in 752ms
```

（首跑冷编译亦全过；唯一 warning 为 expect/actual classes Beta 提示——Room KMP 官方模板固有，加 `-Xexpect-actual-classes` 可消，spike 未加。）

### 3.2 iOS Simulator 实测（验收②③④ 主证据）

```
$ xcrun simctl create S4Probe "com.apple.CoreSimulator.SimDeviceType.iPhone-17" \
    "com.apple.CoreSimulator.SimRuntime.iOS-26-3"   # → AF2D4AAD-2788-41BE-83B0-C5DBBD420991
$ xcrun simctl boot AF2D4AAD-… && xcrun simctl spawn AF2D4AAD-… \
    …/build/bin/iosSimulatorArm64/debugExecutable/probe.kexe
```

原始输出（iOS实测，全文）：

```
[S4] probe start; dbPath=/Users/meow/Library/Developer/CoreSimulator/Devices/AF2D4AAD-2788-41BE-83B0-C5DBBD420991/data/tmp/meowsync-s4.db; callThread=main
[KOIN] SessionStore resolved impl=NSUserDefaults singletonSameInstance=true
[KOIN] PlaylistRepository resolved (interface->RoomPlaylistRepository, db injected)
[KOIN] ApiHeaders resolved (CookieApiHeaders<-SessionStore 消费链闭环)
[KOIN] scoped SyncRoundContext: SyncRoundContext#1 vs SyncRoundContext#2 distinct=true sharesSingletonRepo=true
[KOIN] same-scope re-get sameInstance=true
[KOIN] scopes closed
[ROOM] DbCallback.onCreate fired —— 六表 DDL 在本连接执行
[ROOM] DbCallback.onOpen fired
[ROOM] sqlite_master tables = [downloads, playlist_tombstone, queue_snapshot, room_master_table, sync_meta, synced_kv, synced_playlist]
[ROOM] sixTablesPresent=true missing=[]
[ROOM-DDL] synced_playlist :: CREATE TABLE `synced_playlist` (`playlistId` TEXT NOT NULL, `name` TEXT NOT NULL, `coverImgUrl` TEXT, `trackCount` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `rawJson` TEXT NOT NULL, PRIMARY KEY(`playlistId`))
[ROOM-DDL] synced_kv :: CREATE TABLE `synced_kv` (`key` TEXT NOT NULL, `valueJson` TEXT, `updatedAt` INTEGER NOT NULL, `deleted` INTEGER NOT NULL, `localDirty` INTEGER NOT NULL, PRIMARY KEY(`key`))
[ROOM-DDL] playlist_tombstone :: CREATE TABLE `playlist_tombstone` (`playlistId` TEXT NOT NULL, `deletedAt` INTEGER NOT NULL, `pushed` INTEGER NOT NULL, PRIMARY KEY(`playlistId`))
[ROOM-DDL] queue_snapshot :: CREATE TABLE `queue_snapshot` (`id` INTEGER NOT NULL, `json` TEXT NOT NULL, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`id`))
[ROOM-DDL] downloads :: CREATE TABLE `downloads` (`trackId` TEXT NOT NULL, `playlistId` TEXT, `title` TEXT NOT NULL DEFAULT '', `artist` TEXT NOT NULL DEFAULT '', `state` TEXT NOT NULL, `progress` REAL NOT NULL, `filePath` TEXT, `bytes` INTEGER NOT NULL, `totalBytes` INTEGER, `coverPath` TEXT, `lyricsPath` TEXT, `downloadedAt` INTEGER, `error` TEXT, `updatedAt` INTEGER NOT NULL, PRIMARY KEY(`trackId`))
[ROOM-DDL] sync_meta :: CREATE TABLE `sync_meta` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))
[ROOM] roundtrip byId('pl-001') = SyncedPlaylistEntity(playlistId=pl-001, name=S4歌单, coverImgUrl=null, trackCount=3, updatedAt=1760000000000, deleted=false, rawJson={"trackCount":3})
[ROOM] aliveCount = 1
[SQLITE-RAW] BundledSQLiteDriver 独立复查 tables = [downloads, playlist_tombstone, queue_snapshot, room_master_table, sync_meta, synced_kv, synced_playlist]
[SYNC-READ] request-build path: ApiHeaders.cookieHeader() -> 'ms_session=s4-sync-cookie-token-2026' (callThread=main, 同步返回无回调)
[SYNC-READ] store=NSUserDefaults load() -> 's4-sync-cookie-token-2026' (callThread=main)
[KEYCHAIN] SecItemAdd status=-34018 (0=errSecSuccess)
[KEYCHAIN] SecItemCopyMatching status=-34018（非0=未取到；调用仍同步返回）
[SYNC-READ] store=Keychain load() -> 'null' (callThread=main)
[KEYCHAIN] SecItemDelete status=-34018
[SYNC-READ] 以上为同一同步函数体内直取——无 suspend 标记、无回调、无线程切换点
[S4] VERDICT koinResolve=ok sixTables=true syncRead=true
[S4] probe done
```

要点逐项：

- **DbCallback 建表成功（规格逐字项）**：`DbCallback.onCreate` 在首个 DAO 调用时于 BundledSQLiteDriver 连接上触发——非既有库复开（探针先 `purgeProbeDb` 删四个文件再建）。
- **六表齐建**：sqlite_master 实列 `downloads / playlist_tombstone / queue_snapshot / room_master_table / sync_meta / synced_kv / synced_playlist`（room_master_table 为 Room 自身 identity-hash 表）；六条 CREATE TABLE 原文逐字段与 `app/.../Entities.kt` 对齐——含 `key` 反引号列、downloads 的 `title`/`artist TEXT NOT NULL DEFAULT ''`（v2 列形）。
- **读写回环**：`SyncedPlaylistEntity` insert→`byId` 取回全字段一致；`aliveCount=1`。
- **独立旁证**：同一文件绕开 Room 用 `BundledSQLiteDriver().open()` 重查 sqlite_master，七表一致——非 Room 自说自话。
- **Koin 图**：`single` 两次 `get` 同实例；两个 `named("syncRound")` scope 各产出异实例 `SyncRoundContext#1/#2` 且共享同一 `PlaylistRepository` singleton；同 scope 重 get 同实例；close 正常。
- **同步读**：`cookieHeader()`（请求构造路径占位实现：返回值即 `ms_session=<值>` 头串）在 main 线程同步返回已存值；`SessionStore.load()` 签名无 `suspend`/回调参数，调用现场 `callThread=main` 与实现同线程。
- **Keychain**：SecItem* 三调用均同步返回（OSStatus 立即到手=同步 API 语义成立）；-34018 errSecMissingEntitlement——`simctl spawn` 二进制无 keychain-access-groups/application-identifier entitlements 的预期结果。macOS 实测侧为 -25308 errSecInteractionRequired（无 UI 上下文的 CLI 建项被拒）。真 app 容器内 Keychain 写入无此限制；若 Phase 1 选 Keychain 承载 ms_session，需在真机/sim app 工程内复验一次值回读（当前证据只能证同步性，不能证值可用性——列为 T3 遗留项）。

### 3.3 macOS 本机实测（旁证）

`linkDebugExecutableMacosArm64` → `probe.kexe`（7,470,024 B）直跑，输出与 iOS 实测逐行一致（除 Keychain 行 status=-25308 与 dbPath 为 `/var/folders/…/T/meowsync-s4.db`）。即「编译过 + 建表 + resolve + 同步读」在非 iOS 宿主独立复现。

### 3.4 文件域

```
$ git status --porcelain --untracked-files=all -- spikes/
?? spikes/di-db/.gitignore
?? spikes/di-db/build.gradle.kts
?? spikes/di-db/gradle.properties
?? spikes/di-db/gradle/libs.versions.toml
?? spikes/di-db/gradle/wrapper/gradle-wrapper.jar
?? spikes/di-db/gradle/wrapper/gradle-wrapper.properties
?? spikes/di-db/gradlew
?? spikes/di-db/probe/build.gradle.kts
?? spikes/di-db/probe/src/appleMain/kotlin/meow/meowsync/didb/Platform.kt
?? spikes/di-db/probe/src/commonMain/kotlin/meow/meowsync/didb/AppDatabase.kt
?? spikes/di-db/probe/src/commonMain/kotlin/meow/meowsync/didb/Daos.kt
?? spikes/di-db/probe/src/commonMain/kotlin/meow/meowsync/didb/DiGraph.kt
?? spikes/di-db/probe/src/commonMain/kotlin/meow/meowsync/didb/Entities.kt
?? spikes/di-db/probe/src/commonMain/kotlin/meow/meowsync/didb/Probe.kt
?? spikes/di-db/probe/src/commonMain/kotlin/meow/meowsync/didb/SessionStore.kt
?? spikes/di-db/settings.gradle.kts
```

无 `build/`、`.gradle/`、`.kotlin/`、生成 klib 入库（根 .gitignore 覆盖 + 本目录 .gitignore 救回 wrapper jar）。全仓 `git status --porcelain` 仅此目录 + 本报告。

## 4. DI 选型倾向（spike 观察）

**倾向 Koin**，依据：

- **KMP 适配零装配成本**：koin-core 4.2.2 纯 Kotlin，commonMain 直用；`startKoin{modules()}` 无需平台钩子，`single/factory/scope(named)/scoped` DSL 三行成图，darwin 三 target 一次编过。
- **scope 语义实测成立**：`createScope(id, named)` → `scoped` 实例 scope 隔离、共享 singleton、`close()` 释放——正好是「一次同步回合/一次播放会话」的 Phase 1 需求形状。
- **DB 实例进图可行**：`single<AppDatabase> { buildProbeDatabase() }` 直连 Room KMP builder——T5 换血时 DI 装配持久层的形态已跑通。
- **kotlin-inject 对照**：编译期 codegen（KSP）+ 编译期图完整性检查是优势，但需每个 target 挂 kotlin-inject KSP（与 Room 同挂 kspIosArm64 等多份 processor 的增量成本真实存在），且 scope/assisted-injection 表达不如 Koin 直白；Android 侧 Hilt 面 43 文件机制浅，两者皆可迁——**运行时图的灵活性（测试换 fake、按 server 维度重建子图）对 meowsync 的换服迁移/单测 fake 场景更贴**。
- **风险面**：Koin 的代价是运行期 resolve 失败才暴露（无编译期图校验）——可在 Phase 1 补 `checkModules` 冒烟或用 Koin 4.x 的 compile-time safety 插件兜底；性能上 native 侧无反射，成本可忽略。

## 5. 实测值（新建文件行数/字节数/SHA256）

| 文件 | 行数 | 字节 | SHA256 |
|---|---|---|---|
| spikes/di-db/.gitignore | 1 | 35 | c6e74971e21fbbd024abf9add3baf202390559c02fe899bbc9a76ef1becbc0c8 |
| spikes/di-db/build.gradle.kts | 7 | 285 | 3f4b87dc6b09e2f3948e5ce66afe051b7375c88334b500e63a67e18c7f4c6435 |
| spikes/di-db/gradle.properties | 6 | 260 | 7afc3b0588c78b3172398ae536e2dc9f3ce452f165e88775a310b5d4f214c0e3 |
| spikes/di-db/gradle/libs.versions.toml | 24 | 1270 | 521ba601f77fc5176f5919b08f90007e03c45e7ba6a2ab284426755492e2fbee |
| spikes/di-db/gradle/wrapper/gradle-wrapper.jar | 157* | 47623 | 238e777fcddd7e34f9708186085def2abd6e08e658505b38718d79d74c21abd5 |
| spikes/di-db/gradle/wrapper/gradle-wrapper.properties | 9 | 291 | 9914cd29e9c1c126d305793037f87c169bf561d92055d1889a7764d182d4568c |
| spikes/di-db/gradlew | 248 | 8656 | a5a5c199ba02189ae8c46a334223371a20599d9c298ef65e7540ede4a3f72d59 |
| spikes/di-db/probe/build.gradle.kts | 47 | 1700 | c0c5240eb64b708690d27eacdfb5adbd44de152cb7301f3b520c1e9d84e60706 |
| …/appleMain/…/Platform.kt | 152 | 6006 | 61ede9711ed8a8f63227a26d108ec93b35b1c96fafe6b7dc584d56bb0064162c |
| …/commonMain/…/AppDatabase.kt | 47 | 1636 | c4b4e867a34ec25ca45784fdf7702750b5bdda791eacc402489a19c7a11ef54b |
| …/commonMain/…/Daos.kt | 104 | 3163 | 9852f66a1d26b6404bea728f0bce3fe5553fc482fb809ba5f81c6b60816933e3 |
| …/commonMain/…/DiGraph.kt | 56 | 2239 | 93fa38ec1ed3752591b70beea7833d2b4305a16237bc1de3a6ad6c7ace466c11 |
| …/commonMain/…/Entities.kt | 69 | 1814 | cdc74cb68b8346422081fc901f6200ae2426252a5b875ecf496e54defa915817 |
| …/commonMain/…/Probe.kt | 126 | 5342 | 318902fc9f105dfd9b03ed1afbbae3ced83420280676a9de439da0dc9b556af1 |
| …/commonMain/…/SessionStore.kt | 64 | 2398 | c5dc600fbd014a85fbac39814d9b17d083fea23e9733aa7d8cbb20208c1ce205 |
| spikes/di-db/settings.gradle.kts | 18 | 557 | 366fbf8818e69f84aba9ccc22f27603ddb8b3e0831433f382ff48747d665e163 |

（*gradle-wrapper.jar 为二进制，wc -l 值无意义仅登记。本报告文件自身不计入上表。）

## 6. 遗留项

- **Keychain 值面未证**：两平台 CLI/spawn 场景均因 entitlement 取不到值（-34018/-25308），只证了 API 同步性。若 T3 选 Keychain 存 cookie，需在真 app 容器（.app + entitlements）内复验 `SecItemCopyMatching` 读回——低风险但未闭环；NSUserDefaults 通道已完全闭环可作为保底。
- **Room schema 导出未开**：对齐 Android `exportSchema=false`；Phase 1 若迁移校验需要 DDL 对拍可再开 `room.schemaDirectory`（插件接线已就位）。
- **Flow DAO 未验**：spike 只用 suspend DAO；`observeXxx(): Flow` 在 Room KMP 有官方支持但本探针未实测（Phase 1 T3 落地时顺带验）。
- Koin `single` 内 `buildProbeDatabase()` 为懒实例化（build() 不开连接，首 DAO 调用才 onCreate）——Phase 1 若要求启动期预热需显式 `koin.get<AppDatabase>()` + 首个查询。
