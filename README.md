# 高德噜噜 LSPosed 模块（2.0.12-beta / versionCode 19）

面向高德地图 `17.06.0.2020` 的 LSPosed/Xposed 增强模块源码。当前构建链只改动 `classes2.dex`，`classes.dex` 逐字节保持原版 2.0 基线（31,544 B）。2.0.12-beta 新增「固定首页搜索框」开关（`fix_home_search`，默认开）：锁紧首页滑动面板并把面板整体下移停靠到底部标签栏上沿：搜索框固定、面板底边与底栏对齐，工具行与「回家/去单位」快捷 chips 行保留可见，其余区域全屏展示地图；首页工具网格 5 个独立开关（`kill_tool_rent` / `kill_tool_train` / `kill_tool_scenic` / `kill_tool_shop` / `kill_tool_travel`）、「我的」页订单行与噜噜全景广告卡清理（`kill_mine_orders` / `kill_mine_lulu_promo`）并在布局阶段预隐藏不再闪现，卡片隐藏后的空白收缩，扫街榜首帧改为 `onLayout` 预拦截不再闪现，设置页重构为四个标签（首页 / 净化 / 扩展 / 我的），版本号 versionCode 19。2.0.11 的阿里妈妈开屏拦截、热词与打车卡清理、工具网格精简，2.0.10 的帧率 EGL 守护，2.0.9 的冷启动语音不重设、导航 60 fps 帧率解锁与顺风车车主页修复均保留。

## 功能

- **本地资产注入**（`LocalAssets`）：无 hook；注入 `pending` / `voiceInfoById` / `laneInfoById` / `digitalInfoById`，`clear_pin_once` token 门控清 pin。单点安装全部增强类。
- **商店权益**（`ShopOwned`）：挂 `AmapSkinHook.rewriteResponses` 的 AFTER 链，清单 `shop_owned` 驱动，仅改 AJX 输出；`dump` 默认关闭。
- **原生响应与语音持久化**（`NativeStore`）：挂宿主 `AosResponse.getResponseBodyString` / `getResponseBodyData` AFTER；`shop_native` 驱动；`VoicePin` 持久化已选语音，防止启动回退默认语音；改写 `using/simple`、`ditigal/using/get`、`personalizedNav.ownedList` 及 `SharedPreferences` 中的 `mineSceneCard` / `KEY_DIGITAL_AVATAR_DATA`，使冷启动后「我的 → 我的语音包（领航员）」稳定显示周同学领航员；对周同学会场 `digital/set`（code 95）与 `vassets/use`（code "100000"）拒绝响应做**窗口门控**本地放行。**冷启动不重复设语音**：`VoiceIpEngine.init` BEFORE 读 `current_voice_ipId`，已是 pin 直接放行（`VOICE_INIT_PIN_NATURAL`）；若宿主缓存仍是 123 但 pin 已 `applied`，把 init JSON 改写成 pin id + 版本（`VOICE_INIT_PIN`）；启动后 1.5/4.5/9s 通过 `getVoice(TYPE_ID, pinId)` → `VoiceSquareSpUtil.m(voice)` 对齐宿主 `NaviTtsUsingVoiceJsonData` 缓存（`VOICE_CACHE_PIN`）；`applyPinnedVoice` 在 init 已是 pin（自然或改写）时跳过 `downloadAndSetVoiceIP`（`VOICE_PIN_APPLY_SKIP`），不再每次打开都「设置一遍语音」。
- **首页入口清理**（`EntryCleaner`）：隐藏扫街榜卡片、启动模板占位块与「探索」tab；所有视图层清理均限定在首页子树（`MapHomePageContentView` / `NewQuickServiceView` / `QSScrollContainerV2`），不影响「我的」、皮肤详情、商品评价、商城等其他 AJX 页面；只收缩 `AjxList2` 自身高度与裁剪白色底板，保持原生抽屉滑动。
- **扫街榜首帧不闪现**（`EntryCleaner`）：`AjxAbsoluteLayout#onDraw` / `draw` / `dispatchDraw` 因宿主对新绑定卡片走 willNotDraw 快路径而不可靠，改为 hook `AjxAbsoluteLayout#onLayout` 的 before：按卡片几何（宽 40%~55% 屏宽、高 500~45% 屏高）+ `isHomeSubtree` 命中扫街榜卡片后立即 `hideSaojieView` 并 `setResult(null)` 跳过布局，卡片在首帧绘制前即被隐藏；随后列表自动收缩。
- **固定首页搜索框与空白压缩**（`fix_home_search`，默认开）：hook `SlidableLayout#onInterceptTouchEvent/onTouchEvent` 拦截 `NewQuickServiceView` 触摸滑动，反射置 `mDragEnabled=false`，并把 `setPanelState` 的 `COLLAPSED/EXPANDED/DRAGGING` 全部改写为 `ANCHORED`，面板不再随上滑/下滑移动；`AjxList2#onLayout` AFTER 中 `compactHomeList` 隐藏工具格空行容器（`hideEmptyHomeRows`）、按内容底边裁剪工具格卡并 `translationY` 上移快捷 chips 行，同时对 `AjxList2`/`QSScrollContainerV2`/面板背景套 `ClipBounds`/`ClipDrawable` 裁剪，消除工具区与 chips 之间的大片空白；`compactHomeList` 末尾按底栏（LiteTabBar）顶沿计算位移将整个面板 `translationY` 下移停靠（`HOME_FIX dock ty=..`，±800px 限幅、±2px 收敛判定），面板底边与底栏对齐且快捷 chips 保留；停靠带方向门控——内容尚未裁剪完（底边越过底栏）时不下拉，避免冷启动面板被错误上拉出现空白带；新增 `fastHomeTrimRestore` 帧级回位：宿主切 tab 重建首页重置停靠位移/裁剪时当帧恢复（`sHomeDockTy`/`sHomeClipWant`/`sHomeClipLevel`），无空白闪现；稳定期列表裁剪只增不减，chips 行异步绑定期间不闪隐；关闭开关自动 `restoreHomeCompact`（含停靠位移与快速回位状态复位）。
- **性能与切换流畅修复**：onResume 不再 fork 第二条自循环扫描链（改为一次性 `pokeDecorSync`）；decor 巡检整树结构签名（节点/子计数/可见位）**仅在签名变化时执行全量扫描**，稳态 tick 保持 1s 兜底迟到绑定卡片；`scanPromoList` 增加列表级跳过签名（子项标识+宽高+可见性混 hash，未变且 5s 内扫过直接跳过）；`viewText` 反射读取结果按视图缓存 8s（`viewTextCached`，结构变化整表失效），深度文本扫描单次从 200–900ms 降至数十 ms；我的页补隐藏去掉时间节流、由跳过签名把关（签名一变当帧布局期立即隐藏，重建卡片无闪现）。首页↔「我的」切换 p90 帧时间 1050ms→约 70ms，稳态主线程占用约 2–4%。
- **首页工具网格 5 个独立开关**（`EntryCleaner`，默认开）：`kill_tool_rent` 租车、`kill_tool_train` 火车票机票、`kill_tool_scenic` 景点游玩、`kill_tool_shop` 我的店铺、`kill_tool_travel` 旅游度假；JSON 层剪枝 `toolsRecommend` 与视图层 `tool_box_item` 双通道，关闭开关后对应格子原位恢复（`restoreUnfilteredTools`）。
- **「我的」页清理与空白收缩**（`EntryCleaner`）：`kill_mine_orders` 隐藏「订单 / 收藏 / 待评价 / 高德运动 / 家人地图」整行，`kill_mine_lulu_promo` 隐藏「水豚噜噜全景地图 首发上线」推荐广告卡（图片型无文本横幅按满宽可点击容器 + 相邻卡片锚点 `bannerAnchor` 识别）；以 `isMineList` 特征文本识别「我的」页列表，避免误伤首页信息流；`reflowPromoList` / `shrinkPromoList` / `clipMineContainer` 按最后一个可见卡片底部收缩列表高度并裁剪白色底板，消除大片空白；关闭「去除空白区域」即恢复原始高度与裁剪。两个开关同时接入 `AjxAbsoluteLayout#onLayout` before 预隐藏：进入「我的」页首帧前即隐藏列表内的订单行与噜噜广告卡并跳过布局，`AjxList2#onLayout` AFTER 再扫描收缩，热态重进与稳定态均无闪现。
- **三个推广位独立开关**（`EntryCleaner`，默认均与开屏开关 `kill_splash` 一致为开）：① `kill_splash_alimama`：hook `com.autonavi.minimap.alimama.AlimamaRequestHolder#sendSplashScreen` 阻断阿里妈妈开屏请求（`SPLASH_ALIMAMA`），并在 `ModuleRequest.fetch` 兜底拦截 `alimama/splash_screen`；② `kill_promo_cards`：hook `BaseSearchBar#setHotWordTxt` / `setPreWordTextView` 把运营热词替换为默认提示「查找地点、公交、地铁」并隐藏热词小图标，`requestPreSetWord` 阻断预置词请求；JSON 层移除 `cardList` / `mapBizList` 内卡片字段（`cardName` / `bizName` / `dataKey` / `dataType` / `name` 等）命中 `taxi` 或「打车 / 出租车」的推广卡；③ `kill_tools_grid`：JSON 层仅清理 `toolsRecommend` 下名称命中「更多工具 / 更多 / 扫街 / 秒送 / 订酒店 / 高德出行节」且带 `id/schema/red_dot_key/icon` 的工具项，视图层兜底隐藏资源名含 `tool_box_item` 且文本命中名单的格子；保留驾车、公交、顺风车等刚需入口。三个开关缺省时取 `entry_switches.json` 中 `kill_splash` 的当前值（默认开），可在设置页单独关闭。
- **周同学解锁**（`ZhouUnlock`）：纯 patch 工具类，由 `ShopOwned$1` 在同一条 AFTER 链串联。按精确 ID / 四段会场结构 / 活动任务结构门控，改写商品权益与会场任务状态（`taskList.status=4`），不按名称模糊匹配，不触碰其他商品。
- **导航态帧率解锁**（`FrameRateUnlock`）：清单 `frame_rate` 段 + 设置页「导航帧率解锁」开关双门控；仅导航态按方法参数索引钳制引擎 fps，共 29 条 hook：`GLMapEngine` 6 个公开 setter + 6 个 `private static native nativeSet*Fps`、`AMapController` 5 条、`VMapSceneWrapper` 5 条（含 native）、`MapViewImpl` / `NewMapViewImpl#setNormalRenderFps`、AJX `ModuleMap` / `ModuleAmapCanvas`、`Surface#setFrameRate`；`setFpsControllerEnable` / timer 强制关闭、`setInUserAction` 强制 true；每 2s 通过 `AMapController.getInstance() → getGLMapEngine() → getEngineIDs(0..3)` 复刷并把 `min_fps` 抬到 60。导航态后台线程 `AmapFpsPulse`：300ms `resetRenderTimeInTouch`（每 4 次补 `resetRenderTime`）+ 16ms `requestMapRender` / `requestRender` 持续施压保帧；退出导航、关闭开关或非导航态自动停止，不触碰其他页面。实测导航静止 12 fps → 60 fps、滑动期间稳定 60 fps（`dumpsys SurfaceFlinger --latency`）。
- **帧率 EGL 守护**（`FrameRateUnlock` 内置，默认开）：`GLMapEngine` 三个 EGL 通道——`getAdviseFPS(int)` 在导航态返回目标帧率、`OnEGLAutoDropFrame(int,int,boolean)` 吞掉自动掉帧、`OnEGLRenderFrame(int,int)` 仅在非主线程按 `1e9 / target_fps` 周期 `LockSupport.parkNanos` 节流；按精确参数签名匹配（`int` / `int,int,boolean` / `int,int`），与既有 29 条帧率 hook 叠加生效。门控：`frame_rate.egl_guard`（默认 true）+ 设置页独立开关 `fps_egl_guard`（默认开）+ 导航态；任一关闭即全部惰性返回。`hookMethod` 在部分 LSPosed 版本不可用，故统一用 `hookAllMethods` + 精确签名过滤，安装日志 `EGL_GUARD installed hooks=3/3`。
- **导航态语音与车标保持**（`EntryCleaner` / `NativeStore`）：导航开始时自动查询默认语音不再清空 pin 并重定向为已选语音；`using/simple` 的 `resourceType=6` 条目按 `active.logo` 对齐 `carlogoInfo` 与 `detail`，避免导航车标回退默认/胖虎。
- **顺风车接口白名单**（`AdBlock`）：`kill_ops_feed` 的 `OPS_KEYS` 含宽泛片段 `/ws/valueadded/`，会误伤顺风车 `/ws/valueadded/private_car/*` 与 `/ws/shield/maps/valueadded/private_car/*`，其 `AjxCallback.onSuccess` 被吞掉导致顺风车车主页一直转圈；`AdBlock.hitUrl` 对包含 `private_car` 的 URL 直接返回 null 放行，其余运营推荐拦截不变。
- **开屏检测更新与浅色弹窗**（`LuluUi` / `EntryCleaner`）：高德冷启动首帧 Decor tick（`sTicks==1`）触发 `checkUpdateOnHostResume`，进程内 5 分钟节流、独立线程 GET `releases/latest`（8s 超时），仅发现严格新版本时用显式 `THEME_DEVICE_DEFAULT_LIGHT` 主题弹浅色 AlertDialog（当前/最新版本、更新说明、立即下载 / 稍后）；宿主 `lulu_host_update` 的 `shown_<远端tag>_<本地版本>` 做跨进程同版本只提示一次。已是最新版完全静默。
- **开屏与导航优化**（`EntryCleaner` / `NativeStore`）：`SplashScreenServiceImpl`、`SplashContainerView`、`SplashViewManager`、`NativesModuleSplashScreen` 多层拦截原生开屏广告；检测沉浸式导航服务与导航请求后暂停主线程 Decor 巡检、AJX `onDraw` 判断与高频响应扫描，缓解导航掉帧。
- **设置界面**（`LuluUi`）：首页 / 净化 / 扩展 / 我的四个标签与版本信息同步，净化页集中首页清理开关（含 5 个工具格开关与我的页两个开关）；「关于与支持」提供「加入交流群」（`mqqapi://card/show_pslcard` 直跳 QQ 群 `1105363348`，未装 QQ 自动复制群号）、「作者酷安主页」（`https://www.coolapk.com/u/45496385`）、「公益免费声明」弹窗（每个版本首次进入展示，声明本模块公益免费、如遇收费请举报投诉+退款）与「检查更新」（联动 GitHub Releases，自动 12h 节流 / 手动即时检查，发现新版本提示并跳转官方下载）；全部弹窗显式使用浅色主题，不跟随高德宿主深色对话框。模块 Manifest 已声明 `android.permission.INTERNET`，并为 `SettingsActivity` 声明 Xposed 标准 `de.robv.android.xposed.category.MODULE_SETTINGS` 入口：隐藏桌面图标（禁用 `LauncherAlias`）后，LSPosed 管理器 → 模块 → 应用设置仍可直接打开本页；也可用 `adb shell am start -n com.dsh.amapskinhook/.SettingsActivity` 进入。

## 架构红线

1. 禁止在原始响应体（`AosResponse.getResponseBodyString` / `notifyJs` before / `ModuleRequest.fetch` before）抢先写 `owned=true`，否则 `AmapSkinHook.forceOwned()` 遇 `assetDetails.owned==true` 立即早退。所有响应改写走 `rewriteResponses` AFTER 或 `AosResponse` AFTER。
2. `NativeStore.FORBIDDEN` 不写 `owned` / `ownedForever`、不碰 `assetDetails`；`voiceInfoPatch` 是唯一允许写 `exp_data.owned=true` 的分支（门控 `ip_info` + `exp_data` 且无 `assetDetails`）。
3. 首页清理必须限定首页子树，不得遍历整个 DecorView 的 `AjxList2`。
4. `ZhouUnlock` 不得注册独立 hook，不得做名称/篇章模糊匹配；`patchSet` / `patchUse` 仅在请求窗口内生效。
5. 仅适配高德 `17.06.0.2020`；`16.20` 兼容层禁止启用。

## 目录结构

```text
src/main/java/com/dsh/amapskinhook/   当前生效构建链的 7 个 Java 源码
src/legacy/java/com/dsh/amapskinhook/ 旧增强链源码（未编入当前 classes2.dex）
src/test/java/com/dsh/amapskinhook/   JVM 单元测试（ECJ 编译，android.jar stub）
src/test_stubs/                       编译期 Xposed API / Config stub
scripts/                              构建、打包、版本、回归脚本
assets/local_assets.json              自包含分发清单
samples/                              17.06 实机抓包裁剪样本（用于单元测试）
```

## 构建与回归

构建依赖以下外部材料（**均不包含在本仓库中**）：

- `tools/`：`jre`（JDK 17）、`lib/{ecj,android,json,r8,smali,baksmali,apksigner...}.jar`、`build-tools/android-14`
- `work/smali2_orig/`：原版 2.0 的 `classes2` smali 树（基线）
- `work/sign.jks`：自有签名密钥；通过环境变量 `SIGN_KEY_PASS` 提供口令
- `work/local_assets/local_assets.json` 或设备外部清单

将本仓库文件放回原工作区对应路径后执行：

```bash
export SIGN_KEY_PASS='<你的 keystore 口令>'
bash work/build_ui_local.sh 2.0.12-beta
python work/test_local_assets.py
```

当前基线：**89 PASS / 0 FAIL**；`classes.dex` 31,544 B，`classes2.dex` 258,968 B（038 头校验）。

## 清单与开关

- 资源清单：`/sdcard/Android/data/com.autonavi.minimap/files/local_assets.json`（优先），否则从模块 APK 释放内置清单。
- 首页开关：`/sdcard/Android/data/com.autonavi.minimap/files/entry_switches.json`（`kill_saojie`、`kill_explore`），依次回退 `/sdcard/Download/.amap_skin_entry_switches.json`、`/sdcard/.amap_skin_entry_switches.json`、XSharedPreferences、模块 SP。
- 语音 pin：`/data/user/0/com.autonavi.minimap/files/.amap_skin_voice_pin.json`。
- 推广位开关：`entry_switches.json` 的 `kill_splash_alimama` / `kill_promo_cards` / `kill_tools_grid`（缺省跟随 `kill_splash`，默认 true），首页工具网格 `kill_tools_grid` 亦受其独立控制。
- 首页工具项开关：`kill_tool_rent` / `kill_tool_train` / `kill_tool_scenic` / `kill_tool_shop` / `kill_tool_travel`（默认 true，分别对应租车 / 火车票机票 / 景点游玩 / 我的店铺 / 旅游度假）。
- 「我的」页开关：`kill_mine_orders`（订单收藏待评价行）、`kill_mine_lulu_promo`（噜噜全景广告卡），默认 true；空白收缩跟随 `kill_blank_space`。
- 首页固定：`fix_home_search`（固定首页搜索框并压缩面板空白），默认 true，关闭后恢复面板可滑动与原布局。
- 帧率：`assets/local_assets.json` 的 `frame_rate`（`enabled` / `target_fps` / `min_fps` / `nav_only` / `touch_keep` / `force_render` / `egl_guard`），叠加 UI 开关 `frame_rate_unlock` 与 `fps_egl_guard`（均默认开，可分别关闭）；`LULU_NO_FRAME_RATE=1` 构建不带该段的回退包。

## 诊断日志

`PATCH17_LOAD ... keep=false`、`LOCAL_ASSETS loaded`、`SHOP_OWNED installed after rewriteResponses`、`NATIVE_STORE installed hooks=3`、`VOICE_PIN hooks installed`、`VOICE_PIN_LOADED/APPLIED/CLEARED`、`VOICE_INIT_PIN_NATURAL`、`VOICE_INIT_PIN cur=.. -> ..`、`VOICE_PIN_APPLY_SKIP init=current|rewritten-<id>`、`VOICE_CACHE_PIN` / `VOICE_CACHE_MISS`、`USING_GET_PIN`、`USING_SIMPLE_PIN`、`MINE_SCENE_CARD_PIN`、`DIGITAL_AVATAR_PIN`、`ENTRY_CLEANER installed saojie=.. explore=.. alimama=.. promo=.. tools=..`、`saojie hidden`、`saojie list collapsed`、`HOME_FIX slidable hooks installed`、`HOME_FIX drag locked`、`HOME_FIX panel state pinned .. -> ANCHORED`、`HOME_FIX dock ty=..`、`HOME_FIX empty row hidden`、`HOME_FIX compact bottom=.. listRel=.. shift=..`、`HOME_FIX restored`、`feed card hidden why=..`、`promo list shrunk`、`SPLASH_ALIMAMA hook installed` / `SPLASH_ALIMAMA blocked sendSplashScreen` / `SPLASH_ALIMAMA fetch blocked`、`PROMO_CARDS hotword hooks=3/3` / `PROMO_CARDS blocked requestPreSetWord` / `PROMO_CARDS pruned`、`TOOLS_GRID hidden label=..` / `TOOLS_GRID restored`、`ZHOU_UNLOCK patched entries=14`、`ZHOU_UNLOCK act tasks unlocked`、`ZHOU_UNLOCK digital/set allowed code 95 -> 1`、`ZHOU_UNLOCK vassets/use allowed code 100000 -> 1`、`BOOT_UPDATE onResume/latest/newer/dialog shown/suppressed`、`FRAME_RATE installed hooks=29/29 target=60 min=60 ... egl=true`、`pulse started touch=true force=true target=60`、`EGL_GUARD installed hooks=3/3`、`EGL_ADVISE engine=.. -> 60`、`EGL_DROP_BLOCK OnEGLAutoDropFrame`、`EGL_PACER target=60`、`applied engines=.. max=.. min=.. advise=.. pulse=true`、`clamp <method>[idx] old->floor`、`NAV_OPT`、`NAV_VIS`、`VOICE_INFO_REDIRECT`、`VOICE_KEEP_PIN_AUTO123`、`NATIVE_STORE USING_SIMPLE_CARLOGO`。

## 边界说明

音乐导航中的版权歌曲片段依赖 QQ 音乐账号的云端版权授权，纯客户端无法绕过；本模块仅处理客户端本地权益与资源使用态。
