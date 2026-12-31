package com.dsh.amapskinhook;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Tabbed settings UI for 高德噜噜.
 *
 * Layout mirrors the requested reference style: profile card + status banner +
 * grouped entry cards on the home tab, a bottom tab bar (首页 / 扩展 / 我的)
 * and full-screen sub pages (使用说明 / 运行环境 / 关于与免责声明 / 赞赏作者)
 * with a back bar. All switches read/write the same SharedPreferences file as
 * the original SettingsActivity ("amap_skin_lab").
 */
public final class LuluUi {

    private static final int C_BG = 0xFFF5F7FB;
    private static final int C_CARD = 0xFFFFFFFF;
    private static final int C_TXT = 0xFF1B1E26;
    private static final int C_SUB = 0xFF8B91A0;
    private static final int C_LINE = 0xFFF0F2F6;
    private static final int C_BLUE = 0xFF2F6BFF;
    private static final int C_ARROW = 0xFFC4C9D4;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private static final int[] TINTS = {
        0xFFE8F0FF, 0xFFFFE9F0, 0xFFE6F8EE, 0xFFF0EBFF, 0xFFFFF2E0, 0xFFE4F7FA
    };

    private static final String QQ_GROUP_ID = "1105363348";
    private static final String QQ_PACKAGE = "com.tencent.mobileqq";
    private static final String GITHUB_API_LATEST =
            "https://api.github.com/repos/wangsir6520-sudo/gaodellulu/releases/latest";
    private static final String GITHUB_RELEASES =
            "https://github.com/wangsir6520-sudo/gaodellulu/releases";
    private static final String COOLAPK_URL = "https://www.coolapk.com/u/45496385";
    private static final String DISCLAIMER =
            "本模块为公益免费开发，如果你是买来的，请立即举报投诉+退款。\n\n"
            + "高德噜噜不收取任何费用，不发行授权码、卡密或付费版本；"
            + "任何以本模块名义收费的行为均属欺诈。\n\n"
            + "官方交流群 QQ " + QQ_GROUP_ID + "，欢迎核实与反馈。";

    // emoji, title, desc, key, default("1"/"0")
    private static final String[][] SWITCHES = {
        {"\uD83C\uDFA8", "皮肤解锁", "改写 AJX 授权响应，付费皮肤 / 车标 / 语音本地可用", "skin_enable", "1"},
        {"\uD83D\uDEAB", "去除开屏广告", "吞掉 NativesModuleSplashScreen 的联动数据与转场", "kill_splash", "1"},
        {"\uD83D\uDCC9", "精简运营推荐流", "清空 valueadded / oss / promotion 类接口响应", "kill_ops_feed", "1"},
        {"\uD83D\uDCAC", "地图运营气泡", "实验性：拦截 hint / marquee，可能影响正常提示", "kill_bubble", "0"},
        {"\u2699\uFE0F", "预置资源种子", "免逛商城直接注入噜噜套装，重启后自动补种", "seed", "1"},
        {"\uD83D\uDCCB", "调试日志", "写 .amap_skin_lsp.log 与 logcat，便于排查", "debug_log", "0"},
        {"\u26A1", "导航帧率解锁", "仅导航态解除引擎限频（默认 60 帧），不影响非导航页面", "frame_rate_unlock", "1"},
        {"\uD83D\uDEE1", "帧率 EGL 守护", "导航中 getAdviseFPS 返回目标帧率、阻断自动掉帧、非主线程渲染节流（默认开，与导航帧率解锁联动）", "fps_egl_guard", "1"}
    };

    // 首页净化开关（净化页）
    private static final String[][] CLEAN_SWITCHES = {
        {"\uD83D\uDCD0", "精简首页工具网格", "隐藏「更多工具 / 超划算 / 代驾 / 高德扫街 / 秒送 / 订酒店 / 高德出行节」工具格，保留导航刚需入口", "kill_tools_grid", "1"},
        {"\uD83D\uDE97", "去租车", "隐藏首页工具网格「租车」入口（可单独关闭恢复显示）", "kill_tool_rent", "1"},
        {"\uD83D\uDE86", "去火车票机票", "隐藏首页工具网格「火车票机票」入口（可单独关闭恢复显示）", "kill_tool_train", "1"},
        {"\uD83C\uDFDF", "去景点游玩", "隐藏首页工具网格「景点游玩」入口（可单独关闭恢复显示）", "kill_tool_scenic", "1"},
        {"\uD83C\uDFEA", "去我的店铺", "隐藏首页工具网格「我的店铺」入口（可单独关闭恢复显示）", "kill_tool_shop", "1"},
        {"\uD83E\uDDF3", "去旅游度假", "隐藏首页工具网格「旅游度假」入口（可单独关闭恢复显示）", "kill_tool_travel", "1"},
        {"\uD83D\uDCF0", "去猜你喜欢卡片", "清理首页「猜你喜欢」推荐卡片（信息流与视图双通道）", "kill_feed", "1"},
        {"\uD83C\uDFAC", "去达人卡片", "隐藏「达人任务 / 去达人」推广卡片（信息流与视图双通道）", "kill_talent_cards", "1"},
        {"\uD83C\uDF88", "去活动推广卡片", "隐藏「啾啾环游记 / 天天领现金 / 高德超划算 / 逛冬日去处」等运营活动小卡", "kill_activity_cards", "1"},
        {"\uD83D\uDCCB", "去订单收藏待评价", "隐藏「我的」页订单 / 收藏 / 待评价 / 高德运动 / 家人地图 功能入口行", "kill_mine_orders", "1"},
        {"\uD83C\uDFA1", "去噜噜全景广告", "隐藏「我的」页「水豚噜噜全景地图 首发上线」推荐广告卡", "kill_mine_lulu_promo", "1"},
        {"\uD83C\uDFC6", "去除扫街榜", "剪枝首页「高德扫街榜」入口与榜单推荐", "kill_saojie", "1"},
        {"\uD83E\uDDED", "去除探索", "剪枝底部「探索」标签与探索信息流入口", "kill_explore", "1"},
        {"\uD83C\uDF99", "去长按说话标签", "隐藏底部导航栏「长按说话」语音标签", "kill_tab_voice", "1"},
        {"\uD83D\uDE95", "去打车标签", "隐藏底部导航栏「打车」标签", "kill_tab_taxi", "1"},
        {"\u2B1C", "去除空白区域", "工具格隐藏后自动前移补位，收缩多余空白", "kill_blank_space", "1"},
        {"\uD83D\uDCCC", "固定首页搜索框", "锁紧首页面板：搜索框固定不随上滑移动，同时压缩首页面板空白区域", "fix_home_search", "1"},
        {"\uD83D\uDEAB", "拦截阿里妈妈开屏", "关闭阿里妈妈开屏广告请求通道（默认与开屏总开关一致，可单独关闭）", "kill_splash_alimama", "1"},
        {"\uD83D\uDD0D", "清理搜索热词与打车卡", "搜索栏热词替换为默认提示，信息流 / 地图打车推广卡移除", "kill_promo_cards", "1"},
        {"\uD83D\uDCB5", "去借钱与钱包卡券", "剪枝借钱 / 贷款 / 钱包 / 卡券 / 打车金 等运营入口", "kill_wallet", "1"},
        {"\uD83D\uDC65", "去关注与好友", "剪枝关注 / 好友 / 粉丝 等社交入口数据", "kill_follow", "1"},
        {"\uD83C\uDFAE", "去游戏中心", "剪枝游戏中心 / 小游戏 / 游戏推荐 入口", "kill_game", "1"}
    };

    // key, label, default("1"/"0") -- used by the runtime diagnostics card and reset.
    private static final String[][] DIAG_SWITCHES = {
        {"skin_enable", "\u76ae\u80a4\u89e3\u9501", "1"},
        {"seed", "\u9884\u7f6e\u8d44\u6e90\u79cd\u5b50", "1"},
        {"keep_skin", "\u542f\u52a8\u7ef4\u6301\u5df2\u9009\u76ae\u80a4", "0"},
        {"local_vip", "\u672c\u5730 VIP \u4f1a\u5458", "1"},
        {"kill_splash", "\u53bb\u9664\u5f00\u5c4f\u5e7f\u544a", "1"},
        {"kill_ops_feed", "\u7cbe\u7b80\u8fd0\u8425\u63a8\u8350\u6d41", "1"},
        {"kill_feed", "\u53bb\u731c\u4f60\u559c\u6b22", "1"},
        {"kill_wallet", "\u53bb\u501f\u94b1\u4e0e\u94b1\u5305\u5361\u5238", "1"},
        {"kill_follow", "\u53bb\u5173\u6ce8\u4e0e\u597d\u53cb", "1"},
        {"kill_game", "\u53bb\u6e38\u620f\u4e2d\u5fc3", "1"},
        {"kill_saojie", "\u53bb\u9664\u626b\u8857\u699c", "1"},
        {"kill_explore", "\u53bb\u9664\u63a2\u7d22", "1"},
        {"kill_bubble", "\u5730\u56fe\u8fd0\u8425\u6c14\u6ce1", "0"},
        {"debug_log", "\u8c03\u8bd5\u65e5\u5fd7", "0"},
        {"frame_rate_unlock", "\u5bfc\u822a\u5e27\u7387\u89e3\u9501", "1"},
        {"fps_egl_guard", "\u5e27\u7387 EGL \u5b88\u62a4", "1"},
        {"kill_splash_alimama", "\u963b\u65ad\u963f\u91cc\u5988\u5988\u5f00\u5c4f", "1"},
        {"kill_promo_cards", "\u6e05\u7406\u70ed\u8bcd\u4e0e\u6253\u8f66\u5361", "1"},
        {"kill_tools_grid", "\u7cbe\u7b80\u5de5\u5177\u7f51\u683c", "1"},
        {"kill_tool_rent", "\u53bb\u79df\u8f66", "1"},
        {"kill_tool_train", "\u53bb\u706b\u8f66\u7968\u673a\u7968", "1"},
        {"kill_tool_scenic", "\u53bb\u666f\u70b9\u6e38\u73a9", "1"},
        {"kill_tool_shop", "\u53bb\u6211\u7684\u5e97\u94fa", "1"},
        {"kill_tool_travel", "\u53bb\u65c5\u6e38\u5ea6\u5047", "1"},
        {"kill_talent_cards", "\u53bb\u8fbe\u4eba\u5361\u7247", "1"},
        {"kill_tab_voice", "\u53bb\u957f\u6309\u8bf4\u8bdd\u6807\u7b7e", "1"},
        {"kill_tab_taxi", "\u53bb\u6253\u8f66\u6807\u7b7e", "1"},
        {"kill_blank_space", "\u53bb\u9664\u7a7a\u767d\u533a\u57df", "1"},
        {"fix_home_search", "\u56fa\u5b9a\u9996\u9875\u641c\u7d22\u6846", "1"},
        {"kill_activity_cards", "\u53bb\u6d3b\u52a8\u63a8\u5e7f\u5361\u7247", "1"},
        {"kill_mine_orders", "\u53bb\u8ba2\u5355\u6536\u85cf\u5f85\u8bc4\u4ef7", "1"},
        {"kill_mine_lulu_promo", "\u53bb\u5655\u5655\u5168\u666f\u5e7f\u544a", "1"}
    };

    private static final String[] BOOL_KEYS = {
        "skin_enable", "seed", "keep_skin", "kill_splash", "kill_ops_feed", "kill_bubble",
        "kill_wallet", "kill_follow", "kill_feed", "kill_game", "kill_saojie",
        "kill_explore", "debug_log", "frame_rate_unlock", "fps_egl_guard",
        "kill_splash_alimama", "kill_promo_cards", "kill_tools_grid",
        "kill_talent_cards", "kill_tab_voice", "kill_tab_taxi", "kill_blank_space",
        "kill_activity_cards", "kill_tool_rent", "kill_tool_train", "kill_tool_scenic",
        "kill_tool_shop", "kill_tool_travel", "kill_mine_orders", "kill_mine_lulu_promo",
        "fix_home_search"
    };

    private static final String GUIDE =
        "高德噜噜增强版 · 使用说明\n\n"
        + "【零、页面导航】\n"
        + "底部四个标签：首页（核心功能开关）、净化（首页清理开关）、扩展（使用说明 / 运行环境 / 隐藏图标 / 打开高德）、我的（赞赏作者 / 酷安 @JARVISChenge 作者主页 / 加入我们 QQ 群 / 公益免费声明 / 检查更新 / 关于与免责声明 / 版本信息）。\n"
        + "首次打开会显示公益免费声明：本模块为公益免费开发，如果你是买来的，请立即举报投诉+退款。\n"
        + "「检查更新」联动 GitHub Releases，自动/手动检查新版本并提供官方下载直链。\n"
        + "点击条目进入独立子页面，顶部左侧「‹ 返回」或系统返回键回到上一级。\n\n"
        + "【一、赞助作者】\n"
        + "「我的」页点击「♡ 赞赏作者」进入赞助页，微信或支付宝扫码赞助；赞助完全自愿，不影响任何功能，所得用于后续版本适配与维护。\n\n"
        + "【二、启用步骤】\n"
        + "1. 确认 LSPosed 已激活，模块「高德噜噜」已勾选启用。\n"
        + "2. 作用域仅勾选高德地图主进程 com.autonavi.minimap。\n"
        + "3. 强停高德地图后重新打开，等待 3~6 秒完成皮肤种子与响应 Hook 注入。\n"
        + "4. MIUI 等系统若拦截弹窗：设置 → 应用设置 → 高德噜噜 → 权限 → 后台弹出界面 → 允许。\n\n"
        + "【三、功能开关】（首页，保存在 amap_skin_lab）\n"
        + "skin_enable 皮肤解锁（默认开）\n"
        + "seed 免逛商城注入水豚噜噜套装（默认开）\n"
        + "keep_skin 启动维持已选皮肤（本版已强制关闭，避免锁定噜噜皮肤）\n"
        + "local_vip 本地 VIP 会员状态（默认开）\n"
        + "kill_splash 去除开屏广告（默认开）\n"
        + "kill_ops_feed 精简运营推荐流（默认开）\n"
        + "kill_feed 去除猜你喜欢（默认开）\n"
        + "kill_wallet 精简钱包 / 借钱 / 卡券入口（默认开）\n"
        + "kill_follow 精简关注 / 好友入口（默认开）\n"
        + "kill_game 精简游戏中心入口（默认开）\n"
        + "kill_saojie 去除首页「高德扫街榜」入口（默认开）\n"
        + "kill_explore 去除底部「探索」标签与探索入口（默认开）\n"
        + "kill_bubble 实验性：拦截 hint / marquee（默认关）\n"
        + "frame_rate_unlock 导航帧率解锁（默认开）\n"
        + "fps_egl_guard 帧率 EGL 守护（默认开；导航中 getAdviseFPS 返回目标帧率、阻断 OnEGLAutoDropFrame 自动掉帧、非主线程 OnEGLRenderFrame 渲染节流，仅导航态生效）\n"
        + "kill_splash_alimama 拦截阿里妈妈开屏（默认与 kill_splash 开屏开关一致，可单独关闭）\n"
        + "kill_promo_cards 搜索热词替换为默认提示 + 信息流打车推广卡清理（默认开）\n"
        + "kill_tools_grid 精简首页工具网格，隐藏更多工具 / 超划算 / 代驾 / 高德扫街 / 秒送 / 订酒店 / 高德出行节（默认开）\n"
        + "kill_tool_rent 去租车：隐藏首页工具网格「租车」入口（默认开，可单独关闭恢复）\n"
        + "kill_tool_train 去火车票机票：隐藏首页工具网格「火车票机票」入口（默认开，可单独关闭恢复）\n"
        + "kill_tool_scenic 去景点游玩：隐藏首页工具网格「景点游玩」入口（默认开，可单独关闭恢复）\n"
        + "kill_tool_shop 去我的店铺：隐藏首页工具网格「我的店铺」入口（默认开，可单独关闭恢复）\n"
        + "kill_tool_travel 去旅游度假：隐藏首页工具网格「旅游度假」入口（默认开，可单独关闭恢复）\n"
        + "kill_mine_orders 去订单收藏待评价：隐藏「我的」页订单 / 收藏 / 待评价 / 高德运动 / 家人地图 功能行（默认开）\n"
        + "kill_mine_lulu_promo 去噜噜全景广告：隐藏「我的」页「水豚噜噜全景地图 首发上线」推荐广告卡（默认开）\n"
        + "kill_talent_cards 去达人卡片：隐藏首页「达人任务 / 去达人」推广卡片（默认开）\n"
        + "kill_tab_voice 去底部「长按说话」标签（默认开）\n"
        + "kill_tab_taxi 去底部「打车」标签（默认开）\n"
        + "kill_blank_space 去除空白区域：工具格隐藏后自动前移补位并收缩多余空白（默认开）\n"
        + "fix_home_search 固定首页搜索框：锁紧首页面板，搜索框固定不随上滑移动并压缩面板空白区域（默认开，关闭恢复可拖动与原始高度）\n"
        + "kill_activity_cards 去活动推广卡片：隐藏「啾啾环游记 / 天天领现金 / 高德超划算 / 逛冬日去处」等运营活动小卡（默认开）\n"
        + "debug_log 调试日志（默认关）\n\n"
        + "【四、关闭本地 VIP】\n"
        + "/data/user/0/com.autonavi.minimap/files/.amap_skin_lsp_config.json\n"
        + "写入 \"local_vip\": false 即关闭（默认 true）；删除该项或改回 true 恢复。模块 SP 中的 local_vip=false 同样生效。\n\n"
        + "【五、生效验证】\n"
        + "adb logcat -s AmapSkinLab | grep -E \"STORE_UNLOCK|LOCAL_VIP|FORCED_OWNED|PATCH17_LOAD|ADBLOCK_HOOK\"\n"
        + "出现 PATCH17_LOAD skin=true、ADBLOCK_HOOK、LOCAL_VIP installed、STORE_UNLOCK installed 表示注入成功；进入皮肤页出现 STORE_UNLOCK_HIT 表示改写命中。无 adb 时可在 LSPosed 模块日志查看。\n\n"
        + "【六、常见问题】\n"
        + "Q：皮肤仍显示价格 / VIP 未生效 / 猜你喜欢仍在\n"
        + "1) 检查 LSPosed 作用域是否勾选高德地图，并强停重启；\n"
        + "2) 查日志是否有 LOCAL_VIP installed 与 STORE_UNLOCK installed；\n"
        + "3) 打开对应页面观察是否出现 STORE_UNLOCK_HIT，若没有，把该页面日志提供给开发者补充 Hook 点；\n"
        + "4) 确认未手动关闭 skin_enable / local_vip / kill_feed。\n\n"
        + "Q：皮肤使用后卡顿 / 掉帧\n"
        + "已移除同步磁盘写日志并加入保守关键词快筛；若仍卡顿请提供场景与 logcat。\n\n"
        + "【七、版本】\n"
        + "2.0.1 应用图标更换为水豚噜噜形象；修复 DEX 头校验偏移写错导致的启动闪退；改用 VIP_BRIDGE 后置改写链，使皮肤、本地会员、商店解锁与开屏拦截同时生效。\n"
        + "2.0.2 聚焦高德地图 17.06.0.2020 主链，新增赞助支持；已移除 16.20 兼容层及其探针。\n"
        + "2.0.3 设置页改版为卡片分页：底部「首页 / 扩展 / 我的」标签导航 + 独立子页面（使用说明 / 运行环境 / 关于与免责声明 / 赞赏作者），支持页内「‹ 返回」与系统返回键；「运行环境」页保留「打开高德地图」按钮与日志排查提示。\n"
        + "2.0.4 补齐 native 商城详情通道与全语音资源放行：语音包 / 车标 / 车道级入口与商品详情均可免费设置；恢复车道级噜噜皮肤注入，清单内置自包含分发。\n"
        + "2.0.5 周同学会场六篇章权益与典藏车标闭环解锁；领航员与「我的语音包」冷启动保持；首页入口清理加固并清除扫街榜位天气卡片；「关于与支持」新增加入 QQ 交流群（1105363348）。\n"
        + "2.0.6 新增公益免费声明弹窗、GitHub Releases 版本更新联动与作者酷安主页入口（coolapk.com/u/45496385）；加固开屏广告原生通道拦截；导航期间暂停主线程巡检与高频响应扫描以缓解掉帧。\n"
        + "2.0.7 新增导航态引擎帧率解锁（默认 60 帧、可用「导航帧率解锁」开关一键回退）；修复导航开始时语音回退小高老师、导航车标回退默认/胖虎的问题；首页扫街榜/天气卡/探索 tab 清理防复发；高德开屏时静默检查 GitHub 新版本（浅色提示弹窗、同版本只提示一次）。\n"
        + "2.0.8 正式版：冷启动不再每次重复设置语音（init 已是 pin 直接放行并跳过重放，同时对齐宿主语音缓存）；导航帧率解锁实测导航静止 12 → 60 帧、拖动地图保持 60 帧；修复顺风车车主页一直转圈打不开（运营推荐流拦截不再吞掉顺风车 private_car 接口回调）；版本号升至 2.0.8（versionCode 15），2.0.7 用户可在应用内收到更新提示。\n"
        + "2.0.9 正式版：版本号升至 2.0.9（versionCode 16），内容与 2.0.8 修复版一致——冷启动不再每次重设语音、导航 60 帧、顺风车车主页可正常打开；2.0.7/旧 2.0.8 用户可在高德开屏检测或设置页「检查更新」收到新版提示。\n"
        + "2.0.10 正式版：融合导航帧率 EGL 守护（GLMapEngine 的 getAdviseFPS / OnEGLAutoDropFrame / OnEGLRenderFrame 三通道，仅导航态生效；设置页「帧率 EGL 守护」开关默认开、可单独关闭）；版本号升至 2.0.10（versionCode 17），2.0.9 用户可在高德开屏检测或设置页「检查更新」收到新版提示。\n"
        + "2.0.11 正式版：新增三个独立开关（默认与开屏开关一致）：拦截阿里妈妈开屏通道（AlimamaRequestHolder#sendSplashScreen + 请求兜底）、清理搜索热词与打车推广卡（BaseSearchBar 热词替换默认提示 + 信息流 cardList 打车卡移除）、精简首页工具网格（隐藏更多工具 / 高德扫街 / 秒送 / 订酒店 / 高德出行节）；版本号升至 2.0.11（versionCode 18）。\n"
        + "2.0.12-beta 测试版：设置页改为四页（首页 / 净化 / 扩展 / 我的）；工具网格新增「超划算 / 代驾」清理并修复「更多工具」清理后仍显示的问题（AJX 容器隐藏防恢复 + 禁点）；新增去达人卡片、去活动推广卡片（啾啾环游记 / 天天领现金 等）、去底部「长按说话」/「打车」标签、去除空白区域、去租车 / 去火车票机票 / 去景点游玩 / 去我的店铺 / 去旅游度假 / 去订单收藏待评价 / 去噜噜全景广告 等独立开关；扫街榜榜单卡片改为布局阶段提前拦截，冷启动不再闪现；我的页隐藏卡片后自动收缩空白；「猜你喜欢」卡片清理实际生效（复用 kill_feed）；版本号升至 2.0.12-beta（versionCode 19）。";

    private static WeakReference<LuluUi> current;

    private final Activity act;
    private final SharedPreferences sp;
    private final float den;
    private FrameLayout pageHost;
    private FrameLayout subHost;
    private LinearLayout tabBar;
    private String tab = "home";
    private String sub = null;

    private LuluUi(Activity a) {
        act = a;
        den = a.getResources().getDisplayMetrics().density;
        sp = openPrefs(a);
    }

    public static void install(Activity a) {
        try {
            LuluUi ui = new LuluUi(a);
            try {
                ui.sp.edit().putBoolean("keep_skin", false).apply();
            } catch (Throwable ignore) {
            }
            ui.build();
            current = new WeakReference<LuluUi>(ui);
            try { ui.showDisclaimerIfNeeded(); } catch (Throwable ignore) {}
            try { ui.autoCheckUpdate(); } catch (Throwable ignore) {}
        } catch (Throwable t) {
            try {
                Toast.makeText(a, "界面加载失败：" + t, Toast.LENGTH_LONG).show();
            } catch (Throwable ignore) {
            }
        }
    }

    public static boolean handleBack(Activity a) {
        try {
            LuluUi ui = current == null ? null : current.get();
            if (ui == null || ui.act != a) {
                return false;
            }
            if (ui.sub != null) {
                ui.closeSub();
                return true;
            }
            if (!"home".equals(ui.tab)) {
                ui.showTab("home");
                return true;
            }
        } catch (Throwable ignore) {
        }
        return false;
    }

    private static SharedPreferences openPrefs(Activity a) {
        try {
            return a.getSharedPreferences("amap_skin_lab", Context.MODE_WORLD_READABLE);
        } catch (Throwable t) {
            return a.getSharedPreferences("amap_skin_lab", Context.MODE_PRIVATE);
        }
    }

    // ------------------------------------------------------------------ metrics

    private int dp(float v) {
        return (int) (v * den + 0.5f);
    }

    private static void invoke(Object target, String name, Class[] types, Object[] args) {
        try {
            target.getClass().getMethod(name, types).invoke(target, args);
        } catch (Throwable ignore) {
        }
    }

    private GradientDrawable roundBg(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private GradientDrawable gradBg(int c1, int c2, float radiusDp) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView tv(String s, float size, int color, boolean bold) {
        TextView t = new TextView(act);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) {
            t.setTypeface(Typeface.DEFAULT_BOLD);
        }
        t.setIncludeFontPadding(false);
        return t;
    }

    private LinearLayout.LayoutParams lpFull(int bottomMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.bottomMargin = dp(bottomMargin);
        return lp;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundBg(C_CARD, 22));
        c.setPadding(dp(4), dp(4), dp(4), dp(4));
        return c;
    }

    private View divider(int leftInset) {
        View v = new View(act);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, Math.max(1, dp(1)));
        lp.leftMargin = dp(leftInset);
        v.setBackgroundColor(C_LINE);
        v.setLayoutParams(lp);
        return v;
    }

    private TextView sectionTitle(String s) {
        TextView t = tv(s, 12.5f, C_SUB, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.leftMargin = dp(6);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    // ------------------------------------------------------------------ shell

    private void build() {
        Window w = act.getWindow();
        try {
            // android.jar stub here omits these, so call them reflectively.
            invoke(w, "setStatusBarColor", new Class[]{int.class}, new Object[]{Integer.valueOf(C_BG)});
            invoke(w, "setNavigationBarColor", new Class[]{int.class}, new Object[]{Integer.valueOf(C_CARD)});
            View decor = w.getDecorView();
            int f = decor.getSystemUiVisibility();
            f |= 0x2000; // SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            f |= 0x10;   // SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            decor.setSystemUiVisibility(f);
        } catch (Throwable ignore) {
        }

        FrameLayout root = new FrameLayout(act);
        root.setBackgroundColor(C_BG);

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);

        pageHost = new FrameLayout(act);
        col.addView(pageHost, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        tabBar = new LinearLayout(act);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setBackgroundColor(C_CARD);
        tabBar.setPadding(dp(10), dp(6), dp(10), dp(6));
        invoke(tabBar, "setElevation", new Class[]{float.class}, new Object[]{Float.valueOf(dp(6))});
        col.addView(tabBar, new LinearLayout.LayoutParams(MATCH, WRAP));

        root.addView(col, new FrameLayout.LayoutParams(MATCH, MATCH));

        subHost = new FrameLayout(act);
        subHost.setBackgroundColor(C_BG);
        subHost.setVisibility(View.GONE);
        root.addView(subHost, new FrameLayout.LayoutParams(MATCH, MATCH));

        act.setContentView(root);
        showTab(tab);
    }

    private void refreshTabs() {
        tabBar.removeAllViews();
        String[][] tabs = {
            {"home", "\uD83C\uDFE0", "首页"},
            {"clean", "\uD83E\uDDF9", "净化"},
            {"more", "\uD83E\uDDE9", "扩展"},
            {"mine", "\uD83D\uDC64", "我的"}
        };
        for (int i = 0; i < tabs.length; i++) {
            final String id = tabs[i][0];
            boolean sel = id.equals(tab);
            LinearLayout item = new LinearLayout(act);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(8), dp(4), dp(6));
            if (sel) {
                item.setBackground(roundBg(0xFFE9F1FF, 16));
            }
            TextView ic = tv(tabs[i][1], 17, sel ? C_BLUE : 0xFFB0B5C0, false);
            ic.setGravity(Gravity.CENTER);
            TextView lb = tv(tabs[i][2], 11, sel ? C_BLUE : C_SUB, sel);
            lb.setGravity(Gravity.CENTER);
            lb.setPadding(0, dp(3), 0, 0);
            item.addView(ic);
            item.addView(lb);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, WRAP, 1f);
            ilp.leftMargin = dp(4);
            ilp.rightMargin = dp(4);
            item.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    showTab(id);
                }
            });
            tabBar.addView(item, ilp);
        }
    }

    private void showTab(String id) {
        tab = id;
        sub = null;
        subHost.removeAllViews();
        subHost.setVisibility(View.GONE);
        refreshTabs();
        pageHost.removeAllViews();

        ScrollView sv = new ScrollView(act);
        sv.setClipToPadding(false);
        sv.setVerticalScrollBarEnabled(false);
        sv.setPadding(dp(14), dp(12), dp(14), dp(20));

        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        if ("clean".equals(id)) {
            fillClean(box);
        } else if ("more".equals(id)) {
            fillMore(box);
        } else if ("mine".equals(id)) {
            fillMine(box);
        } else {
            fillHome(box);
        }
        sv.addView(box, new FrameLayout.LayoutParams(MATCH, WRAP));
        pageHost.addView(sv, new FrameLayout.LayoutParams(MATCH, MATCH));
        pageHost.setVisibility(View.VISIBLE);
    }

    // ------------------------------------------------------------------ home

    private void fillHome(LinearLayout box) {
        box.addView(headerCard(), lpFull(14));

        boolean on = sp.getBoolean("skin_enable", true);
        LinearLayout banner = new LinearLayout(act);
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setBackground(gradBg(0xFFDCE9FF, 0xFFF4F9FF, 22));
        banner.setPadding(dp(18), dp(15), dp(16), dp(15));

        LinearLayout bl = new LinearLayout(act);
        bl.setOrientation(LinearLayout.VERTICAL);
        TextView t1 = tv(on ? "增强已启用" : "增强已停用", 17, 0xFF2A5BD7, true);
        TextView t2 = tv(on ? "皮肤解锁 · 开屏拦截 · 入口精简" : "点此查看运行环境与开关状态", 12, 0xFF6B8BC9, false);
        t2.setPadding(0, dp(4), 0, 0);
        bl.addView(t1);
        bl.addView(t2);
        banner.addView(bl, new LinearLayout.LayoutParams(0, WRAP, 1f));

        TextView wm = tv(on ? "已启用" : "已停用", 25, 0x2E2A5BD7, true);
        banner.addView(wm, new LinearLayout.LayoutParams(WRAP, WRAP));
        banner.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                openSub("runtime");
            }
        });
        box.addView(banner, lpFull(18));

        box.addView(sectionTitle("功能开关"));
        LinearLayout card = card();
        for (int i = 0; i < SWITCHES.length; i++) {
            if (i > 0) {
                card.addView(divider(60));
            }
            card.addView(switchRow(SWITCHES[i], TINTS[i % TINTS.length]));
        }
        box.addView(card, new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView tip = tv("开关修改后重启高德地图生效", 11.5f, 0xFFA3A9B6, false);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        tlp.topMargin = dp(14);
        tip.setLayoutParams(tlp);
        box.addView(tip);
    }

    private void fillClean(LinearLayout box) {
        box.addView(sectionTitle("首页净化"));
        LinearLayout card = card();
        for (int i = 0; i < CLEAN_SWITCHES.length; i++) {
            if (i > 0) {
                card.addView(divider(60));
            }
            card.addView(switchRow(CLEAN_SWITCHES[i], TINTS[i % TINTS.length]));
        }
        box.addView(card, new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView tip = tv("开关修改后重启高德地图生效；工具格隐藏后自动填补空白", 11.5f, 0xFFA3A9B6, false);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        tlp.topMargin = dp(14);
        tip.setLayoutParams(tlp);
        box.addView(tip);
    }

    private LinearLayout headerCard() {
        LinearLayout head = new LinearLayout(act);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackground(roundBg(C_CARD, 22));
        head.setPadding(dp(16), dp(14), dp(16), dp(14));

        ImageView av = new ImageView(act);
        Bitmap icon = roundIcon(dp(54));
        if (icon != null) {
            av.setImageBitmap(icon);
        }
        head.addView(av, new LinearLayout.LayoutParams(dp(54), dp(54)));

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(tv("高德噜噜", 19, C_TXT, true));
        TextView v = tv("v" + verName() + " · 本地增强模块", 12, C_SUB, false);
        v.setPadding(0, dp(3), 0, 0);
        col.addView(v);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        lp.leftMargin = dp(13);
        head.addView(col, lp);

        head.addView(tv("\u25CF", 11, 0xFF22C55E, false));
        return head;
    }

    private View switchRow(final String[] def, int tint) {
        final String key = def[3];
        final boolean dflt = "1".equals(def[4]);
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(11), dp(8), dp(11));
        row.setLayoutParams(new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView ic = tv(def[0], 16, C_TXT, false);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(roundBg(tint, 12));
        row.addView(ic, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(tv(def[1], 15.5f, C_TXT, true));
        TextView desc = tv(def[2], 11.5f, C_SUB, false);
        desc.setPadding(0, dp(2), 0, 0);
        desc.setLineSpacing(0f, 1.15f);
        mid.addView(desc);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        mlp.leftMargin = dp(12);
        mlp.rightMargin = dp(4);
        row.addView(mid, mlp);

        Switch sw = new Switch(act);
        sw.setChecked(sp.getBoolean(key, dflt));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) {
                SharedPreferences.Editor ed = sp.edit();
                ed.putBoolean(key, on);
                save(ed);
                Toast.makeText(act, (on ? "已开启 " : "已关闭 ") + def[1] + "，重启高德地图后生效",
                        Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(sw);
        return row;
    }

    // ------------------------------------------------------------------ more

    private void fillMore(LinearLayout box) {
        box.addView(sectionTitle("扩展功能"));
        LinearLayout card = card();
        card.addView(entryRow("\uD83D\uDCD6", "使用说明", "启用步骤、功能开关、常见问题与版本记录",
                TINTS[0], new View.OnClickListener() {
                    public void onClick(View v) {
                        openSub("guide");
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\uD83D\uDCCA", "运行环境", "目标应用、模块版本、运行状态与日志路径",
                TINTS[2], new View.OnClickListener() {
                    public void onClick(View v) {
                        openSub("runtime");
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\uD83D\uDE48", "隐藏桌面图标",
                iconHidden() ? "当前已隐藏 · 点按恢复" : "隐藏后从桌面消失 · 点按立即生效",
                TINTS[3], new View.OnClickListener() {
                    public void onClick(View v) {
                        confirmIcon();
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\uD83D\uDE80", "打开高德地图", "启动高德地图并应用当前开关",
                TINTS[4], new View.OnClickListener() {
                    public void onClick(View v) {
                        launchTarget();
                    }
                }));
        box.addView(card, new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView tip = tv("隐藏桌面图标后可通过 LSPosed 管理器重新进入本页", 11.5f, 0xFFA3A9B6, false);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        tlp.topMargin = dp(14);
        tip.setLayoutParams(tlp);
        box.addView(tip);
    }

    private View entryRow(String emoji, String title, String desc, int tint, View.OnClickListener click) {
        return entryRow(emoji, title, desc, null, tint, click);
    }

    private View entryRow(String emoji, String title, String desc, String right,
                          int tint, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(12), dp(8), dp(12));
        row.setLayoutParams(new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView ic = tv(emoji, 16, C_TXT, false);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(roundBg(tint, 12));
        row.addView(ic, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout mid = new LinearLayout(act);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.addView(tv(title, 15.5f, C_TXT, true));
        TextView d = tv(desc, 11.5f, C_SUB, false);
        d.setPadding(0, dp(2), 0, 0);
        mid.addView(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        lp.leftMargin = dp(12);
        row.addView(mid, lp);

        if (right != null && right.length() > 0) {
            TextView rt = tv(right, 13.5f, C_SUB, false);
            rt.setGravity(Gravity.END);
            rt.setPadding(dp(4), 0, dp(2), 0);
            row.addView(rt, new LinearLayout.LayoutParams(WRAP, WRAP));
        }
        TextView ar = tv("\u203A", 20, C_ARROW, false);
        ar.setPadding(dp(6), 0, dp(4), 0);
        row.addView(ar);
        if (click != null) {
            row.setOnClickListener(click);
        }
        return row;
    }

    // ------------------------------------------------------------------ mine

    private void fillMine(LinearLayout box) {
        box.addView(headerCard(), lpFull(18));

        box.addView(sectionTitle("关于与支持"));
        LinearLayout card = card();
        card.addView(entryRow("\u2661", "赞赏作者", "扫码赞助，助力持续更新", TINTS[1], new View.OnClickListener() {
            public void onClick(View v) {
                openSub("donate");
            }
        }));
        card.addView(divider(60));
        card.addView(entryRow("\uD83C\uDF10", "酷安", "作者主页", "@JARVISChenge", TINTS[0],
                new View.OnClickListener() {
                    public void onClick(View v) {
                        openUrl(COOLAPK_URL);
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\uD83D\uDC65", "加入我们\uD83D\uDC27", "QQ 群 · 交流与反馈（" + QQ_GROUP_ID + "）", "进群", TINTS[2],
                new View.OnClickListener() {
                    public void onClick(View v) {
                        openQqGroup();
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\u26A0\uFE0F", "公益免费声明", "公益免费开发 · 如遇收费请举报投诉+退款", TINTS[3],
                new View.OnClickListener() {
                    public void onClick(View v) {
                        showDisclaimer();
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\u2B06\uFE0F", "检查更新", "当前 v" + verName() + " · 联动 GitHub Releases", TINTS[0],
                new View.OnClickListener() {
                    public void onClick(View v) {
                        checkUpdate(true);
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\u2139\uFE0F", "关于与免责声明", "版本说明、工作原理与免责声明", TINTS[5],
                new View.OnClickListener() {
                    public void onClick(View v) {
                        openSub("about");
                    }
                }));
        card.addView(divider(60));
        card.addView(entryRow("\uD83D\uDCCB", "版本信息", "当前版本 v" + verName() + " · 本地增强模块",
                TINTS[4], new View.OnClickListener() {
                    public void onClick(View v) {
                        openSub("version");
                    }
                }));
        box.addView(card, new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView tip = tv("仅限本地技术研究与学习使用", 11.5f, 0xFFA3A9B6, false);
        tip.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        tlp.topMargin = dp(16);
        tip.setLayoutParams(tlp);
        box.addView(tip);
    }

    /**
     * Open the QQ group card for the community directly. Falls back to the
     * legacy mqqwpa scheme, then to copying the group number when QQ is absent.
     */
    private void openQqGroup() {
        String[] schemes = {
            "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=" + QQ_GROUP_ID
                + "&card_type=group&source=qrcode",
            "mqqwpa://im/chat?chat_type=group&uin=" + QQ_GROUP_ID
                + "&version=1&src_type=web&web_src=null"
        };
        PackageManager pm = act.getPackageManager();
        boolean qqInstalled = false;
        try {
            pm.getPackageInfo(QQ_PACKAGE, 0);
            qqInstalled = true;
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < schemes.length; i++) {
            try {
                Intent in = new Intent(Intent.ACTION_VIEW, Uri.parse(schemes[i]));
                if (qqInstalled) in.setPackage(QQ_PACKAGE);
                act.startActivity(in);
                return;
            } catch (Throwable ignored) {
            }
        }
        for (int i = 0; i < schemes.length; i++) {
            try {
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(schemes[i])));
                return;
            } catch (Throwable ignored) {
            }
        }
        copyQqGroupId();
    }

    private void copyQqGroupId() {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("QQ群号", QQ_GROUP_ID));
            }
            Toast.makeText(act, "QQ 群号 " + QQ_GROUP_ID + " 已复制，请打开 QQ 搜索加入",
                    Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(act, "QQ 群号：" + QQ_GROUP_ID, Toast.LENGTH_LONG).show();
        }
    }

    /** Show the free-and-public-welfare disclaimer once per APK version.
     *  Posted to the decor so the dialog attaches to a fully ready window;
     *  the seen flag is written only after show() succeeds. */
    private void showDisclaimerIfNeeded() {
        final String ver = verName();
        if (ver.equals(sp.getString("disclaimer_version", ""))) return;
        Runnable task = new Runnable() {
            public void run() {
                try {
                    showDisclaimer();
                    SharedPreferences.Editor ed = sp.edit();
                    ed.putString("disclaimer_version", ver);
                    save(ed);
                } catch (Throwable t) {
                    try { android.util.Log.w("AmapSkinLab", "DISCLAIMER_SHOW_ERR " + t); }
                    catch (Throwable ignore) {}
                }
            }
        };
        try {
            // Let the host's built-in 免责声明 dialog settle first so the two
            // dialogs never stack on top of each other on a fresh install.
            act.getWindow().getDecorView().postDelayed(task, 900);
        } catch (Throwable t) {
            try { act.runOnUiThread(task); } catch (Throwable ignore) {}
        }
    }

    private void showDisclaimer() {
        lightDialog(act)
            .setTitle("公益免费声明")
            .setMessage(DISCLAIMER)
            .setPositiveButton("我知道了", null)
            .setNegativeButton("加入交流群", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    openQqGroup();
                }
            })
            .show();
    }

    /**
     * The host (高德地图) uses a dark dialog theme; without an explicit light
     * theme every AlertDialog shown from the host process would be black.
     * THEME_DEVICE_DEFAULT_LIGHT is inlined by javac and does not depend on
     * the host activity theme.
     */
    private static AlertDialog.Builder lightDialog(Context c) {
        return new AlertDialog.Builder(c, android.app.AlertDialog.THEME_DEVICE_DEFAULT_LIGHT);
    }

    /** Silently check GitHub Releases at most once every 12 hours. */
    private void autoCheckUpdate() {
        long last = sp.getLong("last_update_check", 0L);
        long now = System.currentTimeMillis();
        if (now - last < 12L * 3600L * 1000L) return;
        SharedPreferences.Editor ed = sp.edit();
        ed.putLong("last_update_check", now);
        save(ed);
        checkUpdate(false);
    }

    /** Query the latest GitHub Release and prompt when newer than local build. */
    private void checkUpdate(final boolean manual) {
        if (manual) {
            Toast.makeText(act, "正在检查 GitHub 最新版本...", Toast.LENGTH_SHORT).show();
        }
        final String cur = verName();
        try {
            new Thread(new Runnable() {
                public void run() {
                    final String[] rel = parseRelease(httpGet(GITHUB_API_LATEST));
                    try {
                        act.runOnUiThread(new Runnable() {
                            public void run() {
                                if (rel == null) {
                                    if (manual && !act.isFinishing()) {
                                        Toast.makeText(act, "检查失败，请检查网络后重试",
                                                Toast.LENGTH_LONG).show();
                                    }
                                    return;
                                }
                                if (!isNewer(rel[0], cur)) {
                                    if (manual && !act.isFinishing()) {
                                        Toast.makeText(act, "已是最新版本 v" + cur,
                                                Toast.LENGTH_SHORT).show();
                                    }
                                    return;
                                }
                                showUpdateDialog(rel, cur);
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }
            }, "lulu-update-check").start();
        } catch (Throwable t) {
            if (manual) Toast.makeText(act, "检查失败：" + t, Toast.LENGTH_LONG).show();
        }
    }

    private void showUpdateDialog(final String[] rel, String cur) {
        if (act.isFinishing()) return;
        String notes = rel[3] == null ? "" : rel[3];
        if (notes.length() > 360) notes = notes.substring(0, 360) + "...";
        lightDialog(act)
            .setTitle("发现新版本 v" + rel[0])
            .setMessage("当前版本 v" + cur + "，最新版本 v" + rel[0] + "。\n\n"
                    + (notes.length() > 0 ? "更新说明：\n" + notes + "\n\n" : "")
                    + "请从官方 GitHub Release 下载安装包，切勿购买所谓的激活码或付费版。")
            .setPositiveButton("立即下载", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    openUrl(rel[2] != null ? rel[2] : rel[1]);
                }
            })
            .setNeutralButton("发布页", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    openUrl(rel[1]);
                }
            })
            .setNegativeButton("稍后", null)
            .show();
    }

    /* ------------------------------------------------------------------
     * Boot-time update check (host process).
     *
     * EntryCleaner hooks SplashActivity.onResume; on a cold start of 高德地图
     * this queries the GitHub latest release once, and only shows a dialog
     * when a strictly newer version exists. No network request or UI is
     * produced when the module is up to date (apart from the single GET).
     * ------------------------------------------------------------------ */
    private static volatile long sHostUpdateAt;
    private static volatile String sHostUpdateShownTag;
    private static final long HOST_UPDATE_MIN_GAP = 5L * 60L * 1000L;

    /** Called from EntryCleaner's SplashActivity.onResume AFTER hook. */
    public static void checkUpdateOnHostResume(final Activity host) {
        if (host == null) return;
        long now = System.currentTimeMillis();
        if (now - sHostUpdateAt < HOST_UPDATE_MIN_GAP) return;
        sHostUpdateAt = now;
        final String cur = moduleVersion(host);
        if (cur.length() == 0) return;
        try { android.util.Log.i("AmapSkinLab", "BOOT_UPDATE onResume cur=" + cur); }
        catch (Throwable ignore) {}
        try {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        final String[] rel = parseRelease(httpGet(GITHUB_API_LATEST));
                        String tag = rel == null ? "null" : rel[0];
                        boolean newer = rel != null && isNewer(rel[0], cur);
                        try { android.util.Log.i("AmapSkinLab", "BOOT_UPDATE latest=" + tag
                                + " cur=" + cur + " newer=" + newer); }
                        catch (Throwable ignore) {}
                        if (!newer) return;
                        if (rel[0].equals(sHostUpdateShownTag)) return;
                        if (!claimHostUpdatePrompt(host, rel[0], cur)) {
                            try { android.util.Log.i("AmapSkinLab", "BOOT_UPDATE suppressed tag=" + rel[0]); }
                            catch (Throwable ignore) {}
                            return;
                        }
                        sHostUpdateShownTag = rel[0];
                        try {
                            host.runOnUiThread(new Runnable() {
                                public void run() {
                                    showHostUpdateDialog(host, rel, cur);
                                }
                            });
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable t) {
                        try { android.util.Log.w("AmapSkinLab", "BOOT_UPDATE check failed " + t); }
                        catch (Throwable ignore) {}
                    }
                }
            }, "lulu-boot-update").start();
        } catch (Throwable t) {
            try { android.util.Log.w("AmapSkinLab", "BOOT_UPDATE start failed " + t); }
            catch (Throwable ignore) {}
        }
    }

    /** Cross-process one-shot guard: 高德 runs several processes sharing this prefs file. */
    private static boolean claimHostUpdatePrompt(Activity host, String tag, String cur) {
        try {
            SharedPreferences p = host.getSharedPreferences("lulu_host_update", 0);
            String key = "shown_" + tag + "_" + cur;
            if (p.getBoolean(key, false)) return false;
            p.edit().putBoolean(key, true).apply();
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    /** The host Activity belongs to com.autonavi.minimap, so read the module's version explicitly. */
    private static String moduleVersion(Activity host) {
        try {
            String v = host.getPackageManager()
                    .getPackageInfo("com.dsh.amapskinhook", 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    private static void showHostUpdateDialog(final Activity host, final String[] rel, String cur) {
        if (host.isFinishing()) return;
        String notes = rel[3] == null ? "" : rel[3];
        if (notes.length() > 360) notes = notes.substring(0, 360) + "...";
        final String text = "当前版本 v" + cur + "，最新版本 v" + rel[0] + "。\n\n"
                + (notes.length() > 0 ? "更新说明：\n" + notes + "\n\n" : "")
                + "请从官方 GitHub Release 下载安装包，切勿购买所谓的激活码或付费版。";
        try {
            lightDialog(host)
                    .setTitle("发现新版本 v" + rel[0])
                    .setMessage(text)
                    .setPositiveButton("立即下载", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            openHostUrl(host, rel[2] != null ? rel[2] : rel[1]);
                        }
                    })
                    .setNegativeButton("稍后", null)
                    .show();
            try { android.util.Log.i("AmapSkinLab", "BOOT_UPDATE dialog shown v" + rel[0]); }
            catch (Throwable ignore) {}
        } catch (Throwable t) {
            try { android.util.Log.w("AmapSkinLab", "BOOT_UPDATE dialog failed " + t); }
            catch (Throwable ignore) {}
        }
    }

    private static void openHostUrl(Activity host, String url) {
        try {
            host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            try { Toast.makeText(host, "无法打开浏览器，请访问 " + url, Toast.LENGTH_LONG).show(); }
            catch (Throwable ignore) {}
        }
    }

    private void openUrl(String url) {
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            Toast.makeText(act, "无法打开浏览器，请访问 " + url, Toast.LENGTH_LONG).show();
        }
    }

    private static String httpGet(String spec) {
        HttpURLConnection conn = null;
        BufferedReader br = null;
        try {
            conn = (HttpURLConnection) new URL(spec).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "AmapLulu-UpdateCheck");
            if (conn.getResponseCode() != 200) return null;
            br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) > 0 && sb.length() < 262144) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (br != null) br.close(); } catch (Throwable ignore) {}
            try { if (conn != null) conn.disconnect(); } catch (Throwable ignore) {}
        }
    }

    /** Returns {tag(without v), htmlUrl, apkDownloadUrl, releaseNotes}. */
    static String[] parseRelease(String json) {
        if (json == null || json.length() < 10) return null;
        try {
            JSONObject root = new JSONObject(json);
            String tag = root.optString("tag_name", "");
            if (tag.length() == 0) return null;
            if (tag.startsWith("v") || tag.startsWith("V")) tag = tag.substring(1);
            String html = root.optString("html_url", GITHUB_RELEASES);
            String notes = root.optString("body", "");
            String apk = null;
            JSONArray assets = root.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String name = a.optString("name", "");
                    if (name.equals(tag + ".apk")) {
                        apk = a.optString("browser_download_url", "");
                        break;
                    }
                    if (apk == null && name.endsWith(".apk")) {
                        apk = a.optString("browser_download_url", "");
                    }
                }
            }
            return new String[] {tag, html, apk, notes};
        } catch (Throwable t) {
            return null;
        }
    }

    /** Compare dotted numeric versions, e.g. 2.0.6 > 2.0.5. */
    static boolean isNewer(String remote, String local) {
        if (remote == null || local == null) return false;
        String[] a = remote.split("\\.");
        String[] b = local.split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            int x = num(a, i);
            int y = num(b, i);
            if (x != y) return x > y;
        }
        return false;
    }

    private static int num(String[] arr, int i) {
        if (i >= arr.length) return 0;
        try {
            String s = arr[i].replaceAll("[^0-9]", "");
            return s.length() > 0 ? Integer.parseInt(s) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ sub pages

    private String subTitle(String id) {
        if ("guide".equals(id)) {
            return "使用说明";
        }
        if ("runtime".equals(id)) {
            return "运行环境";
        }
        if ("about".equals(id)) {
            return "关于与免责声明";
        }
        if ("donate".equals(id)) {
            return "赞赏作者";
        }
        if ("version".equals(id)) {
            return "版本信息";
        }
        return "";
    }

    private void openSub(String id) {
        sub = id;
        subHost.removeAllViews();

        LinearLayout col = new LinearLayout(act);
        col.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(act);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(6), dp(10), dp(14), dp(6));

        TextView back = tv("\u2039 返回", 15, C_BLUE, false);
        back.setPadding(dp(10), dp(6), dp(10), dp(6));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                closeSub();
            }
        });
        bar.addView(back);
        bar.addView(tv(subTitle(id), 17, C_TXT, true));
        col.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));

        ScrollView sv = new ScrollView(act);
        sv.setClipToPadding(false);
        sv.setVerticalScrollBarEnabled(false);
        sv.setPadding(dp(14), dp(6), dp(14), dp(24));

        LinearLayout body = new LinearLayout(act);
        body.setOrientation(LinearLayout.VERTICAL);
        if ("guide".equals(id)) {
            fillGuide(body);
        } else if ("runtime".equals(id)) {
            fillRuntime(body);
        } else if ("about".equals(id)) {
            fillAbout(body);
        } else if ("donate".equals(id)) {
            fillDonate(body);
        } else {
            fillVersion(body);
        }
        sv.addView(body, new FrameLayout.LayoutParams(MATCH, WRAP));
        col.addView(sv, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        subHost.addView(col, new FrameLayout.LayoutParams(MATCH, MATCH));
        subHost.setVisibility(View.VISIBLE);
        subHost.bringToFront();
    }

    private void closeSub() {
        sub = null;
        subHost.removeAllViews();
        subHost.setVisibility(View.GONE);
    }

    private void fillGuide(LinearLayout body) {
        LinearLayout c = card();
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView t = tv(GUIDE, 13.5f, 0xFF3A404C, false);
        t.setLineSpacing(dp(5), 1f);
        t.setTextIsSelectable(true);
        c.addView(t, new LinearLayout.LayoutParams(MATCH, WRAP));
        body.addView(c, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private View kvRow(String k, String v) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(11), dp(12), dp(11));
        row.setLayoutParams(new LinearLayout.LayoutParams(MATCH, WRAP));
        row.addView(tv(k, 13, C_SUB, false), new LinearLayout.LayoutParams(WRAP, WRAP));
        TextView vv = tv(v, 13, C_TXT, false);
        vv.setGravity(Gravity.END);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        lp.leftMargin = dp(10);
        row.addView(vv, lp);
        return row;
    }

    private void fillRuntime(LinearLayout body) {
        LinearLayout info = card();
        info.addView(kvRow("目标应用", "高德地图  com.autonavi.minimap"));
        info.addView(divider(14));
        info.addView(kvRow("模块版本", "v" + verName() + " · 入口 AmapSkinHook / Patch16"));
        info.addView(divider(14));
        info.addView(kvRow("作用进程", "仅 com.autonavi.minimap 主进程"));
        body.addView(info, lpFull(14));

        LinearLayout run = card();
        run.setPadding(dp(16), dp(14), dp(16), dp(14));
        run.addView(tv("\uD83D\uDCCA 运行信息", 14.5f, C_TXT, true));
        TextView rt = tv(runtimeInfo(), 12.5f, 0xFF4A5060, false);
        rt.setTypeface(Typeface.MONOSPACE);
        rt.setLineSpacing(dp(4), 1f);
        rt.setPadding(0, dp(10), 0, 0);
        rt.setTextIsSelectable(true);
        run.addView(rt, new LinearLayout.LayoutParams(MATCH, WRAP));
        body.addView(run, lpFull(14));

        TextView btn = tv("\uD83D\uDE80 打开高德地图", 15, 0xFFFFFFFF, true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(roundBg(C_BLUE, 16));
        btn.setPadding(0, dp(14), 0, dp(14));
        btn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                launchTarget();
            }
        });
        body.addView(btn, lpFull(14));

        LinearLayout tipc = card();
        tipc.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView tip = tv(
            "排查皮肤 / 会员问题：LSPosed 管理 → 日志 → 搜索 AmapSkinLab，把 MODULE_LOAD、HOOKED、VIP_BRIDGE、STORE_UNLOCK_HIT、REWRITE_ 开头的行截图反馈。",
            12.5f, 0xFF8B91A0, false);
        tip.setLineSpacing(dp(4), 1f);
        tipc.addView(tip, new LinearLayout.LayoutParams(MATCH, WRAP));
        body.addView(tipc, new LinearLayout.LayoutParams(MATCH, WRAP));

        // Per-key switch state, explicit (SP has the key) vs default (code fallback).
        body.addView(sectionTitle("\u5f00\u5173\u72b6\u6001\uff08amap_skin_lab\uff09"));
        LinearLayout st = card();
        st.setPadding(dp(4), dp(4), dp(4), dp(4));
        for (int i = 0; i < DIAG_SWITCHES.length; i++) {
            if (i > 0) {
                st.addView(divider(14));
            }
            String k = DIAG_SWITCHES[i][0];
            boolean dflt = "1".equals(DIAG_SWITCHES[i][2]);
            boolean val = sp.getBoolean(k, dflt);
            boolean saved = sp.contains(k);
            String label = val ? "开" : "关";
            if (!saved) {
                label = label + "\uff08\u9ed8\u8ba4\uff09";
            }
            st.addView(kvRow(DIAG_SWITCHES[i][1], label + "  " + k));
        }
        body.addView(st, lpFull(14));

        TextView rbtn = tv("恢复推荐开关设置", 14.5f, C_BLUE, true);
        rbtn.setGravity(Gravity.CENTER);
        rbtn.setBackground(roundBg(0xFFE9F1FF, 16));
        rbtn.setPadding(0, dp(14), 0, dp(14));
        rbtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirmReset();
            }
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(MATCH, WRAP);
        rlp.bottomMargin = dp(8);
        body.addView(rbtn, rlp);
    }

    private void confirmReset() {
        lightDialog(act)
            .setTitle("恢复推荐开关设置")
            .setMessage("将把皮肤解锁、预置资源种子、启动维持已选皮肤、本地 VIP、开屏拦截、去广告/猜你喜欢等开关恢复为推荐值（皮肤 / VIP / 拦截 全部开启，调试日志与运营气泡关闭）。\n\n恢复后请强停高德地图并重新打开。")
            .setPositiveButton("恢复", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    resetRecommended();
                    Toast.makeText(act, "已恢复推荐开关，请强停高德地图后重新打开", Toast.LENGTH_LONG).show();
                    openSub("runtime");
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void resetRecommended() {
        SharedPreferences.Editor ed = sp.edit();
        for (int i = 0; i < DIAG_SWITCHES.length; i++) {
            ed.putBoolean(DIAG_SWITCHES[i][0], "1".equals(DIAG_SWITCHES[i][2]));
        }
        save(ed);
    }

    private void fillVersion(LinearLayout body) {
        LinearLayout c = card();
        c.setPadding(dp(4), dp(4), dp(4), dp(4));
        c.addView(kvRow("应用", "高德噜噜"));
        c.addView(divider(14));
        c.addView(kvRow("版本", "v" + verName()));
        c.addView(divider(14));
        c.addView(kvRow("版本号", String.valueOf(verCode())));
        c.addView(divider(14));
        c.addView(kvRow("包名", "com.dsh.amapskinhook"));
        c.addView(divider(14));
        c.addView(kvRow("适配高德", "17.06.0.2020"));
        c.addView(divider(14));
        c.addView(kvRow("Hook 入口", "AmapSkinHook / Patch16"));
        body.addView(c, lpFull(14));

        LinearLayout note = card();
        note.setPadding(dp(16), dp(14), dp(16), dp(14));
        TextView t = tv("本模块仅作用于本机高德地图进程，所有改动都在内存中完成，不修改高德安装包。\n\n版本规则：修复缺陷不改变版本号，新增功能才递增版本号。\n\n界面：卡片分页（首页 / 扩展 / 我的）+ 独立子页面。", 12.5f, 0xFF4A5060, false);
        t.setLineSpacing(dp(4), 1f);
        note.addView(t, new LinearLayout.LayoutParams(MATCH, WRAP));
        body.addView(note, new LinearLayout.LayoutParams(MATCH, WRAP));

        TextView ubtn = tv("检查 GitHub 更新", 14.5f, C_BLUE, true);
        ubtn.setGravity(Gravity.CENTER);
        ubtn.setBackground(roundBg(0xFFE9F1FF, 16));
        ubtn.setPadding(0, dp(14), 0, dp(14));
        ubtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                checkUpdate(true);
            }
        });
        body.addView(ubtn, lpFull(14));
    }

    private int verCode() {
        try {
            PackageManager pm = act.getPackageManager();
            return pm.getPackageInfo(act.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    private void fillAbout(LinearLayout body) {
        body.addView(headerCard(), lpFull(14));
        LinearLayout c = card();
        c.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView t = tv(aboutText(), 13.5f, 0xFF3A404C, false);
        t.setLineSpacing(dp(5), 1f);
        t.setTextIsSelectable(true);
        c.addView(t, new LinearLayout.LayoutParams(MATCH, WRAP));
        body.addView(c, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private void fillDonate(LinearLayout body) {
        LinearLayout c = new LinearLayout(act);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.setBackground(roundBg(C_CARD, 22));
        c.setPadding(dp(20), dp(20), dp(20), dp(20));

        Bitmap qr = null;
        try {
            InputStream is = act.getAssets().open("donate_qr.png");
            qr = BitmapFactory.decodeStream(is);
            is.close();
        } catch (Throwable ignore) {
        }
        if (qr != null) {
            ImageView iv = new ImageView(act);
            iv.setImageBitmap(qr);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int s = dp(230);
            c.addView(iv, new LinearLayout.LayoutParams(s, s));
        }

        TextView l1 = tv("扫码赞助，助力持续更新", 17, 0xFFC4871A, true);
        l1.setGravity(Gravity.CENTER);
        l1.setPadding(0, dp(16), 0, 0);
        c.addView(l1);
        TextView l2 = tv("每一份支持都将用于后续版本适配与维护", 13, 0xFF9B8B78, false);
        l2.setGravity(Gravity.CENTER);
        l2.setPadding(0, dp(8), 0, 0);
        c.addView(l2);
        TextView l3 = tv("感谢支持，赞助完全自愿，不影响任何功能", 11.5f, 0xFFA9A093, false);
        l3.setGravity(Gravity.CENTER);
        l3.setPadding(0, dp(6), 0, 0);
        c.addView(l3);
        body.addView(c, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    // ------------------------------------------------------------------ data

    private String verName() {
        try {
            String v = act.getPackageManager().getPackageInfo(act.getPackageName(), 0).versionName;
            if (v != null && v.length() > 0) {
                return v;
            }
        } catch (Throwable ignore) {
        }
        return "2.0";
    }

    private String aboutText() {
        return "高德噜噜 v" + verName() + "\n\n"
            + "功能\n"
            + "· 付费皮肤 / 车标 / 语音本地授权改写\n"
            + "· 开屏广告与运营推荐流精简\n"
            + "· 本地 VIP 会员状态\n"
            + "· 适配高德地图 17.06.0.2020\n\n"
            + "原理\n"
            + "Hook 高德 AJX3 网络桥 ModuleRequest.fetch / notifyJs / notifyResponse 与 "
            + "SharedPreferencesImpl$EditorImpl.putString，仅改写进程内数据，不修改安装包。\n\n"
            + "资源\n"
            + "皮肤与语音资源全部由高德官方服务器下发，本模块不含任何受版权保护的资源文件。\n\n"
            + "免责声明\n\n"
            + "1. 本模块为本地技术研究与学习用途的工具，通过改写高德地图自身进程内的网络响应与本地配置进行功能实验。\n"
            + "2. 本模块不绕过支付、不生成注册码、不分发他人付费内容，所有皮肤与语音资源均由高德官方服务器下发。\n"
            + "3. 使用本模块可能造成账号风控、功能异常或违反《高德地图用户协议》，相关后果由使用者自行承担。\n"
            + "4. 请勿将本模块用于任何商业用途、二次分发或对外传播破解方法。\n"
            + "5. 继续即表示你已阅读并同意以上条款。";
    }

    private String runtimeInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("模块    com.dsh.amapskinhook  v").append(verName()).append('\n');
        sb.append("目标    com.autonavi.minimap（仅主进程）\n");
        sb.append("入口    AmapSkinHook / Patch16\n");
        sb.append("资产通道  本地清单注入（LocalAssets，不注册额外 Hook）\n");
        sb.append("判定      LSPosed 日志搜 LOCAL_ASSETS loaded n=\n");
        sb.append("实机信号  高德启动时弹出 SKIN_LOCAL_ASSETS: 已加载本地资产 N 项\n");
        sb.append("清单路径  /data/user/0/com.autonavi.minimap/files/local_assets/local_assets.json\n");
        sb.append("说明      设置页进程与高德进程隔离，本页不显示实机 Hook 读数\n");
        sb.append("配置    （以下四项为模块配置默认值，非高德实机读数）\n");
        sb.append("皮肤    ").append(sp.getString("skin_resource_id", "shuitunlulu")).append('\n');
        sb.append("车道    ").append(sp.getString("lane_resource_id", "04111111100007739002")).append('\n');
        sb.append("车标    ").append(sp.getString("carlogo_id", "205601070")).append('\n');
        sb.append("语音    ").append(sp.getString("voice_id", "1075")).append('\n');
        int on = 0;
        StringBuilder off = new StringBuilder();
        for (int i = 0; i < BOOL_KEYS.length; i++) {
            String k = BOOL_KEYS[i];
            boolean d = !("kill_bubble".equals(k) || "debug_log".equals(k));
            if (sp.getBoolean(k, d)) {
                on++;
            } else {
                if (off.length() > 0) {
                    off.append(", ");
                }
                off.append(k);
            }
        }
        sb.append("开关    已开 ").append(on).append(" 项");
        if (off.length() > 0) {
            sb.append(" · 已关 ").append(off);
        }
        sb.append('\n');
        sb.append("日志    /data/user/0/com.autonavi.minimap/files/.amap_skin_lsp.log\n");
        sb.append("状态    同目录 .amap_skin_lsp_state.json\n\n");
        sb.append("说明    注入结果请在 LSPosed 日志或 logcat -s AmapSkinLab 核对\n");
        sb.append("        SKIN_MODULE / MODULE_LOAD / PATCH17_LOAD / ADBLOCK_HOOK 齐全即为正常。");
        return sb.toString();
    }

    private void save(SharedPreferences.Editor ed) {
        try {
            ed.commit();
        } catch (Throwable ignore) {
        }
        try {
            File dir = new File(act.getApplicationInfo().dataDir, "shared_prefs");
            File f = new File(dir, "amap_skin_lab.xml");
            if (f.exists()) {
                f.setReadable(true, false);
            }
            dir.setExecutable(true, false);
            dir.setReadable(true, false);
        } catch (Throwable ignore) {
        }
        // Mirror the two home-entry switches into the host's external files
        // directory: the host process cannot read this module's private SP
        // (XSharedPreferences returns an empty map on this LSPosed build),
        // but it can always read its own external app files.
        String[] paths = {
            "/sdcard/Android/data/com.autonavi.minimap/files/entry_switches.json",
            "/sdcard/Download/.amap_skin_entry_switches.json",
            "/sdcard/.amap_skin_entry_switches.json"
        };
        String json = "{\"kill_saojie\":" + sp.getBoolean("kill_saojie", true)
                + ",\"kill_explore\":" + sp.getBoolean("kill_explore", true)
                + ",\"frame_rate_unlock\":" + sp.getBoolean("frame_rate_unlock", true)
                + ",\"fps_egl_guard\":" + sp.getBoolean("fps_egl_guard", true)
                + ",\"kill_splash_alimama\":" + sp.getBoolean("kill_splash_alimama", true)
                + ",\"kill_promo_cards\":" + sp.getBoolean("kill_promo_cards", true)
                + ",\"kill_tools_grid\":" + sp.getBoolean("kill_tools_grid", true)
                + ",\"kill_feed\":" + sp.getBoolean("kill_feed", true)
                + ",\"kill_talent_cards\":" + sp.getBoolean("kill_talent_cards", true)
                + ",\"kill_tab_voice\":" + sp.getBoolean("kill_tab_voice", true)
                + ",\"kill_tab_taxi\":" + sp.getBoolean("kill_tab_taxi", true)
                + ",\"kill_blank_space\":" + sp.getBoolean("kill_blank_space", true)
                + ",\"kill_activity_cards\":" + sp.getBoolean("kill_activity_cards", true)
                + ",\"kill_tool_rent\":" + sp.getBoolean("kill_tool_rent", true)
                + ",\"kill_tool_train\":" + sp.getBoolean("kill_tool_train", true)
                + ",\"kill_tool_scenic\":" + sp.getBoolean("kill_tool_scenic", true)
                + ",\"kill_tool_shop\":" + sp.getBoolean("kill_tool_shop", true)
                + ",\"kill_tool_travel\":" + sp.getBoolean("kill_tool_travel", true)
                + ",\"kill_mine_orders\":" + sp.getBoolean("kill_mine_orders", true)
                + ",\"kill_mine_lulu_promo\":" + sp.getBoolean("kill_mine_lulu_promo", true)
                + ",\"fix_home_search\":" + sp.getBoolean("fix_home_search", true) + "}";
        for (int i = 0; i < paths.length; i++) {
            try {
                File f = new File(paths[i]);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream out = new FileOutputStream(f);
                try {
                    out.write(json.getBytes("UTF-8"));
                } finally {
                    out.close();
                }
                f.setReadable(true, false);
                break;
            } catch (Throwable ignore) {
            }
        }
    }

    // ------------------------------------------------------------------ actions

    private boolean iconHidden() {
        try {
            int st = act.getPackageManager().getComponentEnabledSetting(
                    new ComponentName(act, "com.dsh.amapskinhook.LauncherAlias"));
            return st == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        } catch (Throwable t) {
            return false;
        }
    }

    private void confirmIcon() {
        final boolean hidden = iconHidden();
        String msg = hidden
            ? "恢复后可从启动器正常进入本页。"
            : "隐藏后桌面不再显示「高德噜噜」。\n\n重新进入本页的方式：\n· LSPosed 管理器 → 模块 → 右上角应用设置\n· 或执行：am start -n com.dsh.amapskinhook/.SettingsActivity\n\n确定隐藏？";
        lightDialog(act)
            .setTitle(hidden ? "恢复图标" : "隐藏桌面图标")
            .setMessage(msg)
            .setPositiveButton(hidden ? "恢复" : "隐藏", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    try {
                        ComponentName cn = new ComponentName(act, "com.dsh.amapskinhook.LauncherAlias");
                        act.getPackageManager().setComponentEnabledSetting(cn,
                                hidden ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                       : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                                PackageManager.DONT_KILL_APP);
                        SharedPreferences.Editor ed = sp.edit();
                        ed.putBoolean("icon_hidden", !hidden);
                        save(ed);
                        Toast.makeText(act, hidden ? "图标已恢复" : "图标已隐藏，可用 am start 重新进入",
                                Toast.LENGTH_SHORT).show();
                        act.recreate();
                    } catch (Throwable t) {
                        Toast.makeText(act, "操作失败：" + t, Toast.LENGTH_SHORT).show();
                    }
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    private void launchTarget() {
        try {
            Intent in = new Intent(Intent.ACTION_MAIN);
            in.addCategory(Intent.CATEGORY_LAUNCHER);
            in.setComponent(new ComponentName("com.autonavi.minimap", "com.autonavi.map.activity.SplashActivity"));
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            in.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            act.startActivity(in);
        } catch (Throwable t) {
            Toast.makeText(act, "启动失败：" + t
                    + "\n若是 MIUI 拦截，请到 设置→应用设置→应用管理→高德噜噜→权限→后台弹出界面 选「允许」",
                    Toast.LENGTH_LONG).show();
        }
    }

    private Bitmap roundIcon(int size) {
        Bitmap src = null;
        try {
            InputStream is = act.getAssets().open("icon.png");
            src = BitmapFactory.decodeStream(is);
            is.close();
        } catch (Throwable ignore) {
        }
        if (src == null) {
            try {
                Drawable d = act.getPackageManager().getApplicationIcon(act.getPackageName());
                Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas c0 = new Canvas(b);
                d.setBounds(0, 0, size, size);
                d.draw(c0);
                src = b;
            } catch (Throwable ignore) {
            }
        }
        if (src == null) {
            return null;
        }
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        BitmapShader sh = new BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        Matrix m = new Matrix();
        float s = Math.max((float) size / src.getWidth(), (float) size / src.getHeight());
        m.setScale(s, s);
        sh.setLocalMatrix(m);
        p.setShader(sh);
        c.drawCircle(size / 2f, size / 2f, size / 2f, p);
        return out;
    }
}
