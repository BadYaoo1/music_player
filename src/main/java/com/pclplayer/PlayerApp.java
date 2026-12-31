package com.pclplayer;

import javafx.animation.*;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.binding.Bindings;
import javafx.beans.binding.DoubleBinding;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.DoubleProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.beans.value.ChangeListener;
import javafx.geometry.Insets;
import javafx.scene.effect.DropShadow;
import javafx.scene.effect.GaussianBlur;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.CacheHint;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.*;
import javafx.scene.paint.Color;
import javafx.scene.paint.CycleMethod;
import javafx.scene.paint.LinearGradient;
import javafx.scene.paint.Stop;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.StrokeLineCap;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.Text;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.scene.effect.DropShadow;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;
import javafx.animation.*;
import com.sun.jna.Native;
import com.sun.jna.Library;
import com.sun.jna.platform.win32.WinDef;
import javafx.geometry.Bounds;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PlayerApp extends Application {

    // 主题颜色表：必须声明在所有静态字段之前——后面的 D3_COLOR_PRESETS 等静态初始化会调用 theme()，
    // 若 THEME 初始化晚于它们，theme() 访问到 null 会导致 ExceptionInInitializerError、主窗口起不来。
    // ALL_THEMES 存全部主题（名→色表），THEME 指向当前生效的那张；切换主题时替换引用并重算颜色常量。
    private static final Map<String, Map<String, String>> ALL_THEMES = loadAllThemes();
    private static Map<String, String> THEME = ALL_THEMES.getOrDefault("默认浅蓝", new LinkedHashMap<>());
    private static String currentThemeName = "默认浅蓝";

    private BorderPane root;
    private VBox listContainer;
    private String biliCookie = null;

    private StackPane avatarContainer;
    private ImageView avatarImg;
    private Label avatarPlaceholder;
    private Label accountStatusLabel;      // 设置页「登录状态」，登录/退出后实时刷新

    // ===== 左侧播放区 =====
    private TextField leftTitle;
    private Label leftArtist;
    private Label leftTime;
    private Slider progressSlider;

    // 自定义歌名：key = bvid（B站视频）或 "song:<原标题>"（内置曲目）。
    // 在播放页点击歌名即可直接改，保存到 settings.properties，歌词搜索也用改后的名字。
    private final Map<String, String> customTitles = new HashMap<>();
    private String currentTitleKey = null;
    private String currentOriginalTitle = null;
    private String currentResolvedTitle = null;
    private FavVideo currentFavVideo = null;
    private volatile boolean seeking = false;
    private Button leftPlayBtn;

    // ★ 跳转用：记录当前音频总时长(ms)
    private double lastKnownTotal = 0;

    // ★ 视频封面（4:3 居中裁剪 + 平滑圆角 + 浅蓝边框），放在曲名与播放键之间
    private static final int COVER_H = 176;
    private static final int COVER_W = (COVER_H * 4) / 3;
    private static final double COVER_RADIUS = 14;
    private ImageView leftCover;
    private LyricView lyricView;            // 播放页歌词视图（置于右侧区域，与播放列表二选一）
    private Rectangle leftCoverClip;
    private StackPane leftCoverFrame;
    private String leftCoverBvid = null;
    private volatile String foliaCoverUrl = null;   // 当前曲目封面 URL，供 Folia 注入用（loadAndSetCover 时缓存）
    private final ObjectProperty<Image> leftCoverImg = new SimpleObjectProperty<>();
    private VBox leftInfo;                       // 左侧标题/歌手容器（切歌时淡入滑入）
    private Timeline coverBreathTl = null;       // 播放时封面缓慢"呼吸"动画
    private boolean coverBreathing = false;
    private DropShadow coverShadow = null;        // 封面悬停浮起阴影

    // ===== 顶部导航"播放"按钮引用 =====
    private NavButton playNavButton;

    // ===== 选项卡滑动指示器（PCL2 风格核心）=====
    private Region tabIndicator;
    private HBox tabBox;
    private final List<NavButton> navButtons = new ArrayList<>();

    // ===== 设置页 =====
    private int currentSettingsTab = 0;
    private final List<StackPane> settingsNavCells = new ArrayList<>();
    private StackPane settingsContentArea;
    // 设置页分类切换批次号：连点侧栏时靠它作废尚未执行完的旧切换，避免塞回过期面板
    private int settingsSwitchToken = 0;
    private Timeline settingsSwitchOutTL;      // 设置页旧面板的滑出动画（连点时需停掉上一条）
    private Timeline settingsSwitchInTL;       // 设置页新面板的滑入动画（连点时先停掉，避免与滑出抢属性）

    // ===== 窗口尺寸响应：大窗口时主要文字适当放大 =====
    private double uiFontScale = 1.0;          // 主要文字字号倍率（1.0~1.28）
    private PauseTransition uiScaleDebounce;   // 拖拽缩放时的去抖，避免每帧刷字体
    private Timeline tabIndicatorTL;           // 顶部导航选中指示条的滑动动画

    // ===== 工具箱：下载音乐 =====
    private File downloadDir = null;             // 下载目录（null 时默认用 用户目录/Music/PlainBMusicPlayer）
    private volatile boolean downloading = false;
    private volatile boolean downloadCancel = false;

    // ===== 工具箱：人声分离 =====
    // 惰性创建：VocalSeparationService 依赖 ONNX Runtime（ai.onnxruntime.*），
    // 如果在字段初始化时就 new，一旦运行环境缺 onnxruntime jar，PlayerApp 构造阶段就会
    // NoClassDefFoundError 直接闪退。改成用到时才创建，这样缺依赖只会让分离功能报错，不影响启动。
    private volatile VocalSeparationService separationService = null;
    private volatile boolean separating = false;
    /** 上次选择的分离输出目录（null = 默认 音乐/分离结果） */
    private File separationOutDir = null;
    /** 当前面板上的模型状态文字：面板重建时替换，下载线程通过它刷新 */
    private Label sepModelStatusLabel = null;
    private volatile SeparationModel sepPanelSelectedModel = null;
    // 模型后台下载状态与面板解耦：关掉设置页下载继续，再进来能接着显示进度
    private final Map<String, Double> modelDownloadProgress = new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<String> modelDownloading = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, String> modelDownloadError = new java.util.concurrent.ConcurrentHashMap<>();

    // ===== 歌单页（左导航三大块：创建的收藏夹 / 我追的合集 / 追番与追剧）=====
    private int currentFavTab = 0;
    private final List<StackPane> favNavCells = new ArrayList<>();
    private StackPane favContentArea;
    private List<BangumiItem> bangumiCache;
    private final Map<Long, List<FavVideo>> seasonEpCache = new HashMap<>();

    // ===== 歌单记忆：记录上次选择的收藏夹 =====
    private FavFolder lastSelectedFolder = null;
    Map<FavFolder, List<FavVideo>> folderVideoCache = new HashMap<>();

    // ===== 本地歌单（拖入文件夹/歌曲创建，只改本地记录，不碰 B 站收藏夹）=====
    private final List<LocalPlaylist> localPlaylists = new ArrayList<>();
    private LocalPlaylist lastLocalPlaylist = null;    // 歌单页当前选中的本地歌单（拖入歌曲的目标）
    private List<FavVideo> localPlayingSongs = null;   // 本地歌单正在播放的队列
    private VBox localRowsBox = null;                  // 当前本地歌单的歌曲列表容器
    private ComboBox<LocalPlaylist> localPlaylistCombo = null;
    private Label localStatusLabel = null;
    private boolean localComboSync = false;            // 程序化切换本地歌单下拉时跳过回调
    private StackPane dropOverlay = null;              // 拖入音频时的全窗提示层

    // ===== B 站音频播放器 =====
    private BiliAudioPlayer audioPlayer;

    // key 区分类型："F"+收藏夹id / "S"+合集season_id，避免两套 id 撞号串数据
    private final Map<String, List<FavVideo>> favCache = new HashMap<>();
    private final Set<String> favLoading = new HashSet<>();

    /**
     * 收藏夹分页拉取的增量回调（在后台线程调用）：每解析完一页就回调一次，
     * 让 UI 能把已拉取的条目立刻显示出来，而不必等整个收藏夹拉完。
     */
    private interface FavPageSink {
        /**
         * @param page  本页新增的条目（已跨页去重），调用方可安全持有
         * @param total 收藏夹媒体总数，接口没给时为 0
         * @param done  是否已是最后一页
         */
        void onPage(List<FavVideo> page, int total, boolean done);
    }

    // 歌单页当前渲染的数据源（渐进加载时随拉取进度增长），滚动懒加载监听读它拿最新数据
    private List<FavVideo> favRenderData = null;
    // 歌单页渲染批次号：每次重新渲染（切换收藏夹/命中缓存）都会自增。
    // 异步回调凭它判断自己是否已经过期，避免把上一个收藏夹的条目追加进当前列表
    private volatile int favRenderToken = 0;
    // 歌单页滚动懒加载监听。同一个 ScrollPane 会被多个收藏夹复用，重复绑定会让监听器累积
    private ChangeListener<Number> favScrollListener = null;
    // 歌单页 tab 切换批次号：连点时靠它作废尚未执行的旧淡出回调
    private int favSwitchToken = 0;
    // 程序化 setValue 会触发 onAction，用此标志让那次回调跳过，避免收藏夹被加载两次
    private boolean suppressFavAction = false;
    // 切换收藏夹：列表整体淡出的动画（连点时要停掉上一条）与本次目标收藏夹的 key
    private Timeline favListFadeOut = null;
    private String favPendingKey = null;
    // 歌单页列表行单独承载，与尾部状态行分开。
    // 好处是追加新行时只动 favRowsBox，不必把状态行反复 remove/add
    private VBox favRowsBox = null;
    private Label favStatusLabel = null;
    // 内容没填满视口时自动补批：否则首屏那点行撑不出滚动条，永远触发不了滚动加载
    private ChangeListener<Number> favFillListener = null;
    // 渐近加载是否还在进行（决定滚到底时该补行还是该等新数据）
    private volatile boolean favStreaming = false;

    // ===== 歌单同步数据 =====
    private List<FavVideo> syncedVideos = null;
    private String syncedFolderTitle = null;
    private ScrollPane playlistScroll = null;   // 播放页右侧列表的滚动容器（启动异步加载后需重新填充）
    private Label playlistTitleLabel = null;    // 播放页歌单标题
    private ChangeListener<Number> playlistScrollListener = null; // 懒加载监听（重复填充时需先移除旧的）
    private List<FavVideo> playlistData = null;     // 播放页列表当前数据源

    // ===== 搜索页 =====
    private HBox searchPageCache = null;            // 搜索页缓存：切走再回来保留关键词与结果
    private TextField searchField = null;
    private VBox searchResultsBox = null;
    private Label searchStatusLabel = null;
    private final List<FavVideo> searchResults = new ArrayList<>();
    private volatile int searchToken = 0;           // 连点搜索时作废旧请求的回调
    private final List<String> searchHistory = new ArrayList<>();   // 最近搜索（最多 10 条，落盘保存）
    private HBox searchHistoryBox = null;           // 历史词条容器（无结果时才显示）
    private Button searchBtnRef = null;             // 「搜索」按钮引用：搜索中切换文案/禁用
    private volatile boolean searching = false;     // 是否正在搜索（防重复请求）
    private int playlistLoadedCount = 0;            // 已渲染的行数（懒加载进度，滚动到指定歌曲时需要它）

    private static final String COOKIE_FILE =
            System.getProperty("user.home") + "/.pcl-player/bili_cookie.txt";

    /** 自定义背景图片目录：放在软件目录下，用户把图片直接丢进去即可，设置页下拉里能选到 */
    private static final String BG_DIR = new File(appHomeDir(), "backgrounds").getAbsolutePath();

    /** 软件所在目录：打包版取 exe 同级目录（jar 在 <安装目录>\app 下），开发环境取工作目录 */
    private static File appHomeDir() {
        try {
            File code = new File(PlayerApp.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (code.isFile()) {                       // 打包版：<安装目录>\app\xxx.jar
                File app = code.getParentFile();
                if (app != null && app.getParentFile() != null) return app.getParentFile();
                if (app != null) return app;
            }
        } catch (Exception ignored) {
            // 取不到就用工作目录兜底
        }
        return new File(System.getProperty("user.dir", "."));
    }

    // ===== 单实例：防止重复启动（开发版与打包版 exe 共用同一把锁）=====
    /**
     * 必须持有一个强引用：文件锁依附于 FileChannel/Lock 对象，
     * 一旦被 GC 回收，锁会随之释放，多开守卫就失效了。
     */
    private static FileChannel instanceChannel;
    private static FileLock instanceLock;
    // 单实例 IPC：第二个实例连本地回环端口，通知已运行的实例把窗口显示/置顶
    private static final int IPC_PORT = 19999;
    private static java.net.ServerSocket ipcServer = null;
    private static PlayerApp appInstance = null;   // 供 IPC 线程回调已有实例的窗口操作

    // ===== 播放设置（持久化到 settings.properties）=====
    private static final String SETTINGS_FILE =
            System.getProperty("user.home") + "/.pcl-player/settings.properties";
    /** 本地歌单存储：每行 "P<TAB>歌单名" 或 "S<TAB>音频文件绝对路径" */
    private static final String LOCAL_PLAYLIST_FILE =
            System.getProperty("user.home") + "/.pcl-player/local_playlists.txt";
    /** 拖入字体的持久化副本存放目录（位于应用数据目录下），原文件挪走/删除也不影响 */
    private static final String FONTS_DIR =
            System.getProperty("user.home") + "/.pcl-player/fonts";

    /** 嵌入字体：Computer Modern Unicode Italic（cmunit.otf，自由字体可嵌入分发）。
     *  运行时从 jar 资源加载并探测其字体族名（如 "CMU Serif"），供中/英文歌词字体选项使用。 */
    public static String EMBEDDED_CM_FAMILY = null;
    private boolean autoPlayOnStartup = false;      // 启动时自动播放上一首
    private String loopMode = "列表循环";            // 列表循环 / 单曲循环 / 随机播放
    private int defaultVolume = 50;                 // 0~100
    private boolean highAudioQuality = true;        // true=高音质(192K)，false=标准音质(128K)
    // 播放页右侧区域显示什么："歌词"=歌词视图，"播放列表"=当前收藏夹列表
    // 默认"播放列表"：保留原本可点选歌曲的列表界面，歌词为可选视图
    private String playPageDisplay = "播放列表";
    // 当前是否处于歌词模式（供空态提示等绑定用，避免列表模式下误显"暂无歌词"）
    private final BooleanProperty lyricModeActiveProp = new SimpleBooleanProperty(false);
    // 右侧区域两个可切换层的引用（播放列表层 / 歌词层），以及它们的容器
    private BorderPane rightBorderPane;
    private StackPane rightStack;
    private VBox playlistLayer;
    private VBox rightLyricLayer;

    // 歌词设置：齿轮按钮 + 延伸在主窗口右侧外部的独立面板
    private Stage primaryStage;
    private Button lyricGearBtn;

    // ===== 播放页左侧：点赞 / 收藏（与 B 站同步） =====
    private Button likeBtn;
    private Button favBtn;
    private volatile boolean likedCurrent = false;   // 当前曲目是否已点赞
    private String actionsBvid = null;               // 按钮状态对应的 bvid（避免重复请求）
    private Stage favFolderStage = null;             // 收藏夹选择窗口
    private volatile List<Long> favedFolderIds = Collections.emptyList();  // 当前视频所在收藏夹
    private volatile int likeCount = 0, favCount = 0;                      // 点赞数 / 收藏数
    private volatile long currentAid = 0;                                  // 当前视频 aid（收藏接口用）
    // B 站风格图标（Material 图标路径，24×24）
    private static final String ICON_THUMB_UP =
            "M1 21h4V9H1v12zm22-11c0-1.1-.9-2-2-2h-6.31l.95-4.57.03-.32c0-.41-.17-.79-.44-1.06"
            + "L14.17 1 7.59 7.59C7.22 7.95 7 8.45 7 9v10c0 1.1.9 2 2 2h9c.83 0 1.54-.5 1.84-1.22"
            + "l3.02-7.05c.09-.23.14-.47.14-.73v-2z";
    private static final String ICON_STAR =
            "M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z";
    private Stage lyricSettingsStage;   // 独立窗口，贴主窗口右外侧

    // 免责声明：首次启动弹窗，用户点"我同意"后置 true，不再显示
    private boolean disclaimerShown = false;

    // Folia 首次全屏启动提示（退出全屏方式 + 原作者声明），确认一次后不再显示
    private boolean foliaFullscreenTipShown = false;

    // 系统托盘：关闭主窗口时最小化到托盘而非退出（不支持时退化为直接退出）
    private boolean trayAvailable = false;
    private boolean trayExit = false;
    private java.awt.SystemTray systemTray = null;
    private java.awt.TrayIcon trayIcon = null;
    private Stage trayMenuStage = null;   // 点击托盘图标弹出的 JavaFX 菜单（绕过 AWT 原生菜单的中文方块问题）
    private boolean trayPressHandled = false; // 右键"按下"是否已处理，防止松手二次触发
    private VBox lyricSettingsPanel;
    private Label lyricTitleLabel;       // 标题"歌词设置"，按背景自适应黑白
    private Label lyricOffsetLabel;
    private java.awt.Robot screenRobot;  // 用于采样标题背后屏幕像素，决定黑白
    private long lastContrastSample = 0; // 节流：避免每帧都截图
    private Color lyricTitleColor = themeColor("titleDark");  // 标题当前颜色（用于平滑插值）
    private Timeline lyricTitleAnim;     // 标题黑白切换的过渡动画
    private VBox lyricSourceList;
    private ScrollPane lyricSourceScroll;   // 「可选来源」列表滚动区（按主窗口高度自适应列表高度用）
    private double lyricSessionOffset = 0;   // 本次打开面板累计的偏移（秒）
    private String currentLyricQuery = null;  // 当前歌词对应的查询词（用于多来源拉取/保存）
    private int lyricSourceFetchToken = 0;    // 拉取来源的请求序号，丢弃过期结果，避免"卡在加载中"
    /** 各来源最近一次拉取到的候选列表：来源名 -> 候选歌曲；点"获取"只补某个来源后据此重绘 */
    private Map<String, List<BiliUidLyricService.LyricCandidate>> lastCandidateMap;
    private GridPane mainContentCache;        // 播放页只构建一次，避免切回时重建 LyricView/设置面板导致状态错乱
    private boolean useLyricRendererFX = false;  // 是否启用 LyricRendererFX 3D 桌面歌词悬浮窗
    // 全局快捷键管理器（Windows 下挂全局键盘钩子；非 Windows 自动禁用）
    private final HotkeyManager hotkeyManager = new HotkeyManager();
    /** 3D 桌面歌词水平位置：左 / 中 / 右（对应 LyricRendererFX.LyricConfig.anchorX） */
    private String lyricAnchor = "左";
    /** 3D 桌面歌词水平锚点（0=最左，1=最右），连续可调；左/中/右 只是三个常用预设 */
    private double d3AnchorX = 0.18;
    /** 设置页里的水平位置滑块（快捷按钮需要反向同步它的值） */
    private Slider lyricAnchorSlider;

    // ===== 3D 歌词可调参数（默认即 LyricRendererFX 原版值，可在设置里调整，实时生效）=====
    private double d3RotateZ = 30, d3MinScale = 0.7, d3MaxScaleBoost = 2.0, d3AffectRows = 8.0,
                  d3TransRange = 1.1, d3ZoomPower = 3.0, d3ScaleBig = 1.55, d3ScaleSmall = 0.75;
    private double d3StrokeWidth = 0.7;          // 3D 歌词文字描边宽度（0=关闭），屏幕像素≈该值
    private boolean d3StrokeAuto = false;        // 3D 歌词描边：默认关闭背景自动反色，固定为比文字深一点的外框
    private boolean d3BlurEnabled = true;         // 3D 歌词上下高斯模糊开关（关掉后远近行只保留缩放/透明度层次）
    private boolean d3AutoFlipRotate = true;      // 3D 歌词偏到右半边时是否自动反转旋转角（保持立体观感一致）
    private int d3ScreenIndex = 0;                // 3D 桌面歌词显示在哪块屏幕（0=主屏，多屏时可选 1/2/...）
    /** 3D 歌词配色方案名（来自 resources/lyric3d_colors.json，默认"青蓝（默认）"） */
    private String d3ColorScheme = "青蓝（默认）";
    // 3D 配色表：方案名 → [暗背景高亮色, 亮背景高亮色, 光晕色]，顺序来自 JSON
    private static final Map<String, String[]> D3_COLOR_PRESETS = loadD3ColorPresets();
    private static final String D3_COLOR_DEFAULT = "青蓝（默认）";
    private double lastProgressMs = 0;           // 最近一次播放进度（毫秒），用于驱动 3D 歌词悬浮窗

    // ===== Folia 全屏歌词视觉 =====
    private Stage foliaStage = null;
    private WebView foliaWebView = null;
    private WebEngine foliaEngine = null;
    private Button foliaBtn = null;
    private com.sun.net.httpserver.HttpServer foliaHttpServer = null;
    private int foliaHttpPort = -1;
    // Folia 接管声音期间：记录打开前的状态，关闭时恢复
    private boolean foliaOwningAudio = false;      // 本次 Folia 是否已接管声音（决定关闭时是否恢复）
    private boolean foliaResumedMain = false;     // 关闭 Folia 时是否需要恢复主播放器播放
    private boolean foliaPrevRendererFX = false;  // 打开前 3D 歌词悬浮窗是否开启
    private double foliaPrevProgressMs = 0;       // 打开 Folia 时的主播放器进度（Folia 加载期间的起点）
    private long foliaOpenWallTime = 0;            // 打开 Folia 的墙钟时间，用于关闭时推算进度
    // 浏览器存活监控：最后一次请求 HttpServer 的墙钟时间戳
    private volatile long foliaLastReqWallTime = 0;
    private Thread foliaWatchdogThread = null;
    private volatile boolean foliaWatchdogRunning = false;
    private long lastFoliaAudioLog = 0;  // __audio 日志限流
    private long lastFoliaStateLog = 0; // /api/state 日志限流
    // Folia 关闭时上报的最终状态（sendBeacon），用于把进度/播放态同步回主播放器
    private volatile double foliaCloseSec = -1;      // <0 表示没有收到关闭上报
    private volatile boolean foliaClosePlaying = false;
    private volatile long foliaCloseReportedAt = 0;  // 收到关闭上报的墙钟时间；收到新请求会清零（说明只是刷新页面）

    // ===== 歌词设置 =====
    /** 歌词来源顺序，元素取自 qq / netease / kugou，按顺序尝试 */
    private List<String> lyricSourceOrder = BiliUidLyricService.DEFAULT_SOURCE_ORDER;
    private int lyricFontSize = 16;
    private Color lyricHighlight = LYRIC_COLORS.get("蓝色");
    /** 歌词字体（分中英文）：中文/汉字字符用 lyricFontCN，英文/拉丁字符用 lyricFontEN */
    private String lyricFontCN = "Microsoft YaHei";
    private String lyricFontEN = "Computer Modern Italic";
    /** 拖入的自定义字体文件路径（持久化，重启后重新加载）；空=未使用 */
    private String lyricFontCNPath = "";
    private String lyricFontENPath = "";
    /** 是否加粗歌词：开启后普通行也用粗体（当前行始终加粗） */
    private boolean lyricBold = true;
    // ===== 歌词字体候选（分中英文）=====
    // 系统字体有几百个，全塞进下拉框根本没法挑，这里只列常用的一小撮（按"系统里存在"过滤，
    // 实际可选 5~10 个）；需要别的字体仍可把 ttf/otf 直接拖进下拉框。
    private static final List<String> LYRIC_FONT_CN_CANDIDATES = List.of(
            "Microsoft YaHei", "Microsoft YaHei UI", "DengXian", "SimHei", "SimSun",
            "KaiTi", "FangSong", "Source Han Sans CN", "Noto Sans CJK SC",
            "PingFang SC", "Heiti SC", "Microsoft JhengHei");
    private static final List<String> LYRIC_FONT_EN_CANDIDATES = List.of(
            "Segoe UI", "Arial", "Calibri", "Tahoma", "Verdana", "Georgia",
            "Times New Roman", "Cambria", "Consolas", "Courier New", "Trebuchet MS");
    /** 嵌入字体在界面上的选项名（不是系统族名，resolveLyricFont 负责映射到真实族） */
    private static final String EMBEDDED_FONT_OPTION = "Computer Modern Italic";
    private String lastPlayedBvid = null;           // 上次播放的 BV 号，启动恢复用
    // 上次播放所属收藏夹（启动时据此自动加载该收藏夹，填充播放页列表并支持连播）
    private long lastFolderId = 0;
    private String lastFolderTitle = null;
    private int lastFolderCount = 0;
    private boolean lastFolderSeason = false;
    // 上次播放所属收藏夹所在的歌单页 tab：0=创建的收藏夹，1=我追的合集
    // 不记这个的话，进入歌单页会默认停在 tab 0，用 tab 0 的第一个收藏夹把恢复的收藏夹覆盖掉
    private int lastFavTab = 0;
    // 用户是否真的进过歌单页。没进过的话 currentFavTab 还是默认值 0，
    // 退出时若拿它覆盖 lastFavTab 会把上次记录的正确 tab 冲掉
    private boolean favTabVisited = false;
    private volatile boolean exitStateSaved = false;   // 退出落盘去重（多个钩子会重复触发）
    private boolean pauseOnReady = false;           // 恢复上次播放但保持暂停态：媒体就绪后立即暂停（一次性标志）

    // ★ 无限滚动用
    private int loadedVideoCount = 0;
    private static final int VIDEO_PAGE_SIZE = 30;
    // 歌词设置中每个候选歌曲预览显示的歌词行数（点击"使用"才应用完整歌词）
    private static final int CANDIDATE_PREVIEW_LINES = 3;
    // "可选来源"列表区的最大高度：超过则内部滚动，避免候选过多把整个面板撑得过长
    private static final double SOURCE_LIST_MAX_H = 230;
    // 「可选来源」列表区的最小高度：主窗口太矮时的兜底（列表内部仍可滚动，不会丢内容）
    private static final double SOURCE_LIST_MIN_H = 90;
    /**
     * 下拉框统一行高（px）：按钮区单元格与弹出层选项行必须一致。
     * JavaFX 弹出层的高度按「按钮区单元格」的行高计算，若实际选项行更高，
     * 列表底部就会顶出弹出层边框一点（行数越多越明显）。
     */
    private static final double COMBO_ROW_H = 29;
    // 歌词设置"可选来源"中每个来源搜索到的候选歌曲数量（同来源多首匹配，每首一个可选版本）
    private static final int SOURCE_CANDIDATE_COUNT = 5;

    // ★ 窗口保持原尺寸不变
    private static final double MIN_W = 775, MIN_H = 435;
    private static final double INIT_W = MIN_W, INIT_H = MIN_H;
    private static final double RADIUS = 7;
    private static final double EDGE = 10;
    private static final int SHADOW_M = 32;     // 窗口投影留白：root 相对舞台内缩 32px，顶边缩放需扣除该偏移

    // ===== 外观设置（可实时生效并落盘）=====
    private int windowOpacity = 100;       // 窗口不透明度 50~100
    private int windowCornerRadius = 7;     // 窗口圆角半径 0~20
    private int coverCornerRadius = 14;     // 播放页封面圆角半径 0~30
    private int titleBarOpacity = 60;       // 顶栏不透明度 30~100（磨砂玻璃；越低越能透出桌面）
    private int frostGrain = 14;            // 磨砂强度 0~30：顶栏磨砂颗粒 + 浅蓝背景模糊共用
    private int bgBlueOpacity = 100;        // 浅蓝背景不透明度 0~100（越低蓝越淡、越透出白色底；与顶栏互不干扰）
    private int bgBlueBlur = 14;            // 浅蓝背景高斯模糊强度 0~30（0=清晰无模糊；与顶栏磨砂颗粒互不干扰）
    private int whiteBgOpacity = 100;       // 白色底不透明度 0~100（越低越透，桌面从白色底透出；与浅蓝层叠加）
    private Rectangle rootClip;             // 窗口圆角裁剪：随"圆角半径"实时更新
    private BorderPane titleBar;            // 顶栏：随顶栏不透明度/磨砂强度实时更新（磨砂颗粒，保持原样）
    private boolean cardBlurEnabled = true; // 播放页左/右卡片毛玻璃：局部 DWM 模糊窗口背后桌面（仅 Windows）
    private String backgroundImagePath = null; // 自定义背景图片路径（PCL 风格），null = 未设置
    private int bgImageOpacity = 100;          // 背景图片不透明度 0~100
    private int bgImageBlur = 0;               // 背景图片模糊强度 0~30（边缘用图形拉伸补足，不会露白边）
    private Pane bgImageLayer;                 // 背景图片层：位于白底/淡蓝层之上、页面内容之下
    private Canvas bgImageCanvas;              // 背景图的绘制画布（按 cover 精确裁切，避免宽高比错乱）
    private Image bgSourceImage;               // 已解码的原始背景图（模糊重算时复用，避免重复读盘）
    private String appTheme = "默认浅蓝";    // 当前主题名（持久化到 settings.properties）
    private VBox leftPlayer;                // 播放页左侧卡片节点（毛玻璃区域之一）
    private WinDef.HWND mainHwnd = null;    // 主窗口原生句柄（毛玻璃用，惰性获取）

    // ===== 主播放器主题颜色 helper（THEME 字段已在类开头声明，保证初始化顺序） =====
    private static String theme(String key) { return THEME.getOrDefault(key, ""); }
    /** 取主题色，缺省时回退到已有键：新增的键（如 navBarTop）只在需要的主题里写，
     *  旧主题文件没有这些键也不会取到空串导致样式失效。 */
    private static String themeOr(String key, String fallbackKey) {
        String v = THEME.get(key);
        return (v == null || v.isEmpty()) ? theme(fallbackKey) : v;
    }
    private static Color themeColor(String key) { return Color.web(theme(key)); }
    private static Color themeColor(String key, double alpha) { return Color.web(theme(key), alpha); }
    /** 把主题色转成 {r,g,b} 数组（供逐帧插值/动画用） */
    private static int[] themeRgb(String key) {
        Color c = themeColor(key);
        return new int[]{(int) (c.getRed() * 255), (int) (c.getGreen() * 255), (int) (c.getBlue() * 255)};
    }

    /** 从 resources/player_theme.json 读取全部主题（项目无 JSON 库，按固定格式极简解析）。
     *  结构为 themes 数组，每个对象含 name + 若干色值。返回 名→色表 的有序 Map。 */
    private static Map<String, Map<String, String>> loadAllThemes() {
        Map<String, Map<String, String>> all = new LinkedHashMap<>();
        try (java.io.InputStream is = PlayerApp.class.getResourceAsStream("/player_theme.json")) {
            if (is != null) {
                String json = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                // 逐个 { ... } 对象解析（每个主题一个对象，最外层 themes 数组对象会被正则跳过——它含嵌套）
                java.util.regex.Matcher obj = java.util.regex.Pattern.compile("\\{([^{}]*)\\}").matcher(json);
                while (obj.find()) {
                    String body = obj.group(1);
                    String name = jsonField(body, "name");
                    if (name == null) continue;
                    Map<String, String> m = new LinkedHashMap<>();
                    java.util.regex.Matcher mm = java.util.regex.Pattern
                            .compile("\"([A-Za-z][A-Za-z0-9]*)\"\\s*:\\s*\"(#[0-9A-Fa-f]{3,8})\"")
                            .matcher(body);
                    while (mm.find()) m.put(mm.group(1), mm.group(2));
                    if (!m.isEmpty()) all.put(name, m);
                }
            }
        } catch (Exception e) {
            System.err.println("[theme] 读取 player_theme.json 失败: " + e);
        }
        if (all.isEmpty()) all.put("默认浅蓝", defaultThemeColors());
        return Collections.unmodifiableMap(all);
    }

    /** 内置默认主题色（文件缺失兜底，与 JSON 里"默认浅蓝"一致） */
    private static Map<String, String> defaultThemeColors() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("bg", "#FAFAFA"); m.put("panel", "#FFFFFF");
        m.put("primary", "#1976D2"); m.put("primaryLight", "#1565C0");
        m.put("text", "#1F2937"); m.put("textSub", "#6B7280");
        m.put("border", "#E5E7EB"); m.put("card", "#FFFFFF"); m.put("cardHover", "#F0F7FF");
        m.put("btnBg", "#E3F0FE"); m.put("rightBg", "#E8F1FA"); m.put("white", "#FFFFFF");
        m.put("black", "#000000"); m.put("gradientEnd", "#E3F2FD");
        m.put("textActive", "#1976D2"); m.put("textInactive", "#E3F0FE");
        m.put("selectedText", "#0B3D91"); m.put("selectedBg", "#E8F3FF");
        m.put("coverBg", "#EAF3FE"); m.put("coverBorder", "#BBDEFB");
        m.put("cardBorder", "#D6E6F7"); m.put("divider", "#E3F0FE");
        m.put("avatarOnline", "#66BB6A"); m.put("avatarOffline", "#42A5F5");
        m.put("loginSuccess", "#2E7D32"); m.put("dangerClose", "#E53935");
        m.put("titleDark", "#1F2937"); m.put("blue", "#1976D2"); m.put("green", "#2E7D32");
        m.put("orange", "#EF6C00"); m.put("purple", "#6A1B9A"); m.put("red", "#C62828");
        m.put("d3Dark", "#00DCFF"); m.put("d3Bright", "#007DAF"); m.put("d3Glow", "#00C8FF");
        m.put("scrollThumbLight", "#BBDEFB"); m.put("scrollThumbDeep", "#42A5F5");
        m.put("sliderTrackActive", "#90CAF9"); m.put("checkboxRing", "#D1D5DB");
        m.put("favCellText", "#374151"); m.put("tooltipText", "#DDDDDD");
        m.put("trayBorder", "#C9CED6"); m.put("trayText", "#444444");
        m.put("trayHoverBg", "#E9EBEF"); m.put("trayHoverText", "#222222");
        return m;
    }

    // 这些颜色常量随主题切换重算（不再是 final），切换主题时由 applyThemeColors() 更新
    private static String C_BG = theme("bg"), C_PANEL = theme("panel");
    private static String C_PRIMARY = theme("primary"), C_PRIMARY_LIGHT = theme("primaryLight");
    private static String C_TEXT = theme("text"), C_SUB = theme("textSub");
    private static String C_BORDER = theme("border"), C_CARD = theme("card"), C_CARD_HOV = theme("cardHover");
    private static String C_BTN_BG = theme("btnBg");
    private static String C_RIGHT_BG = theme("rightBg");

    private static Color NAV_BG_TRANSPARENT = Color.web(themeOr("navActiveBg", "white"), 0.0);
    private static Color NAV_BG_ACTIVE = Color.web(themeOr("navActiveBg", "white"), 1.0);

    /**
     * 切换应用主题（在外观设置里点主题卡片的选择按钮时调用）。
     * 切换后：替换 THEME 指向、重算颜色常量、重建主界面控件树（CSS setStyle 颜色在控件创建时写入，必须重建才生效），
     * 并持久化。重建在主内容缓存层进行，尽量保留当前所在页面。
     */
    private void applyTheme(String name) {
        Map<String, String> colors = ALL_THEMES.get(name);
        if (colors == null) return;
        currentThemeName = name;
        appTheme = name;
        THEME = colors;
        applyThemeColors();
        // 重建播放页缓存（其中用 setStyle 着色的控件必须重建才换色）。
        // 只有当当前正停在播放页时才替换显示中的页面；在设置页点主题按钮时绝不动当前页，
        // 否则会把设置面板换成播放页、导致画面错乱。设置面板由调用方 refreshAppearancePanel() 单独刷新。
        mainContentCache = createMainContent();
        if (isOnPlayerPage() && centerStack != null && currentCenterPage != null) {
            ScrollPane fresh = wrapInScroll(mainContentCache, false);
            int idx = centerStack.getChildren().indexOf(currentCenterPage);
            if (idx >= 0) {
                centerStack.getChildren().set(idx, fresh);
                currentCenterPage = fresh;
            }
        }
        // 同步顶栏/背景等由主题派生的动态样式
        // centerWhiteBg 是创建时一次性 setStyle 的，切主题必须重新写背景色，
        // 否则深色主题下主内容变浅色字、底层却仍是白底 → 背景"坏掉"
        if (centerWhiteBg != null) centerWhiteBg.setStyle("-fx-background-color:" + C_PANEL + ";");
        applyTitleBarFrost();
        applyBgBlueFrost();
        refreshRootGlass();
        // 顶栏导航选项：文字/选中底色在创建时取色，切主题后需要主动重刷
        for (NavButton nb : navButtons) nb.refreshTheme();
        if (lyricView != null) lyricView.setHighlightColor(lyricHighlight);
        // 静态 CSS 里写死的进度条/滚动条配色，用动态样式表按当前主题覆盖
        applyDynamicThemeCss();
        // 右侧歌单与搜索结果的选中行/左侧高亮条是内联 setStyle 着色的，颜色常量已换，需按新主题重刷一次
        refreshRightPlaylistSelection();
        refreshSearchSelection();
        // 搜索页缓存里的卡片颜色是创建时写死的，丢弃缓存让下次进入时按新主题重建
        searchPageCache = null;
        saveSettings();
        System.out.println("[theme] 切换主题 → " + name);
    }

    /** 注入一段随主题变化的样式表（覆盖 pcl_style.css / scrollbar.css 中写死的配色） */
    private void applyDynamicThemeCss() {
        if (root == null || root.getScene() == null) return;
        String primary = theme("primary");
        String primaryLight = theme("primaryLight");
        String deep = theme("blue");
        String thumb = theme("scrollThumbLight");
        String track = rgba(primary, 0.18);
        // 选择器必须与静态 CSS 同特异性（带 :vertical/:horizontal）才会覆盖，同特异性下后加载的样式表生效。
        // 滑块 hover 保持与常态同色：以前 hover 变深蓝会被误看成"变细变蓝"的 bug。
        String css = ""
                + ".progress-slider > .track{-fx-background-color:" + track + ";}\n"
                + ".progress-slider > .thumb{-fx-background-color:" + primary + ";"
                + "-fx-effect:dropshadow(gaussian," + rgba(primary, 0.35) + ",5,0,0,0);}\n"
                + ".progress-slider:hover > .thumb{-fx-background-color:" + deep + ";}\n"
                + ".volumeSlider .thumb{-fx-background-color:" + primaryLight + ";}\n"
                + ".scroll-pane .scroll-bar:vertical .thumb,.scroll-pane .scroll-bar:horizontal .thumb{"
                + "-fx-background-color:" + thumb + ";-fx-background-insets:0;-fx-background-radius:7px;}\n"
                + ".scroll-pane .scroll-bar:vertical .thumb:hover,"
                + ".scroll-pane .scroll-bar:horizontal .thumb:hover{"
                + "-fx-background-color:" + thumb + ";-fx-background-insets:0;-fx-background-radius:7px;}\n"
                // 歌词设置面板用的是静态 CSS 里写死的白卡片/深色字，暗色主题下要按主题重刷
                + ".lyric-card{-fx-background-color:" + theme("panel") + ";-fx-border-color:" + theme("border") + ";}\n"
                + ".lyric-card:hover{-fx-border-color:" + rgba(primary, 0.45) + ";}\n"
                + ".lyric-card-title,.lyric-row-name{-fx-text-fill:" + theme("text") + ";}\n"
                + ".lyric-sub,.lyric-row-cnt,.lyric-line-preview,.lyric-loading{-fx-text-fill:" + theme("textSub") + ";}\n"
                + ".lyric-pill{-fx-background-color:" + theme("btnBg") + ";-fx-text-fill:" + primary + ";}\n"
                + ".lyric-pill:hover{-fx-background-color:" + theme("cardHover") + ";}\n"
                + ".lyric-arrow{-fx-text-fill:" + primary + ";}\n";
        // 用临时文件而不是 data: URI：JavaFX 的样式表加载走 URL 流，data 协议不保证可用。
        // 每次切换写新文件名（JavaFX 按 URL 缓存已解析的样式表，同名文件不会重新解析）。
        try {
            Path dir = Paths.get(System.getProperty("java.io.tmpdir"), "pcl-player");
            Files.createDirectories(dir);
            Path file = dir.resolve("theme-" + (++themeCssSeq) + ".css");
            Files.write(file, css.getBytes(StandardCharsets.UTF_8));
            String url = file.toUri().toString();
            Scene sc = root.getScene();
            if (themeCssUrl != null) sc.getStylesheets().remove(themeCssUrl);
            sc.getStylesheets().removeIf(s -> s.startsWith("data:text/css"));
            sc.getStylesheets().add(url);
            themeCssUrl = url;
        } catch (Exception ex) {
            System.err.println("[theme] 动态样式表写入失败：" + ex.getMessage());
        }
    }

    private String themeCssUrl = null;
    private int themeCssSeq = 0;


    /** 切换主题后重算所有颜色常量（C_* / NAV_*），让静态常量的引用也跟着换色 */
    private static void applyThemeColors() {
        C_BG = theme("bg"); C_PANEL = theme("panel");
        C_PRIMARY = theme("primary"); C_PRIMARY_LIGHT = theme("primaryLight");
        C_TEXT = theme("text"); C_SUB = theme("textSub");
        C_BORDER = theme("border"); C_CARD = theme("card"); C_CARD_HOV = theme("cardHover");
        C_BTN_BG = theme("btnBg"); C_RIGHT_BG = theme("rightBg");
        NAV_BG_TRANSPARENT = Color.web(themeOr("navActiveBg", "white"), 0.0);
        NAV_BG_ACTIVE = Color.web(themeOr("navActiveBg", "white"), 1.0);
        NAV_BG_HOVER = Color.web(themeOr("navActiveBg", "white"), 0.15);
        NAV_TEXT_ACTIVE = Color.web(themeOr("navActiveText", "textActive"));
        NAV_TEXT_INACTIVE = Color.web(themeOr("navInactiveText", "textInactive"));
        LYRIC_COLORS = createLyricColors();   // 歌词高亮色也跟主题走
    }

    // 淡蓝层横向滑动的弹性插值器（ease-out-back）：先快、轻微过冲再回弹归位，更灵动
    private static final Interpolator BLUE_SPRING = new Interpolator() {
        private final double c1 = 2.0, c3 = c1 + 1;
        @Override protected double curve(double t) {
            double p = t - 1;
            return 1 + c3 * p * p * p + c1 * p * p;
        }
    };

    // 中心区：固定白底（背景恒为白）+ 可左右平移的淡蓝层 + 透明页面
    private StackPane centerStack;
    private Region centerWhiteBg;
    private Region bgBlue;
    private Node currentCenterPage;        // 当前 center 里的页面 ScrollPane
    private int pendingNavIndex = 0;       // 即将切换到的导航索引：0播放 1歌单 2搜索 3设置
    private Timeline centerSwitchTL;       // 页面切换时间轴（快速连点先收尾再开新动画）
    private ScrollPane csOldWrapped;       // 切换中被淡出的旧页面包装，结束/打断时移除

    // ===== 歌词设置：来源顺序与高亮色 =====
    // LinkedHashMap 保证下拉框按插入顺序展示
    private static final Map<String, List<String>> LYRIC_SOURCE_ORDERS = createLyricSourceOrders();
    private static final String[] LYRIC_SOURCE_LABELS =
            LYRIC_SOURCE_ORDERS.keySet().toArray(new String[0]);
    private static Map<String, Color> LYRIC_COLORS = createLyricColors();

    private static Map<String, List<String>> createLyricSourceOrders() {
        Map<String, List<String>> m = new LinkedHashMap<>();
        // 字幕固定作为最后的兜底来源（三个平台都没搜到才用），但来源顺序文案要如实写出来。
        // 标签也承担"旧配置失效"的作用：老版本存的是不带字幕后缀的标签，读不到就回落到默认顺序。
        m.put("网易云 → 酷狗 → QQ → B站字幕", List.of("netease", "kugou", "qq"));
        m.put("QQ音乐 → 网易云 → 酷狗 → B站字幕", List.of("qq", "netease", "kugou"));
        m.put("酷狗 → QQ → 网易云 → B站字幕", List.of("kugou", "qq", "netease"));
        return Collections.unmodifiableMap(m);
    }

    private static Map<String, Color> createLyricColors() {
        Map<String, Color> m = new LinkedHashMap<>();
        m.put("蓝色", themeColor("blue"));
        m.put("绿色", themeColor("green"));
        m.put("橙色", themeColor("orange"));
        m.put("紫色", themeColor("purple"));
        m.put("红色", themeColor("red"));
        return Collections.unmodifiableMap(m);
    }

    /** 从 resources/lyric3d_colors.json 读取 3D 歌词配色方案（项目无 JSON 库，这里按固定格式极简解析）。
     *  返回 LinkedHashMap 保持文件里的顺序；解析失败回退到内置默认青蓝，保证程序始终可用。 */
    private static Map<String, String[]> loadD3ColorPresets() {
        Map<String, String[]> m = new LinkedHashMap<>();
        try (java.io.InputStream is = PlayerApp.class.getResourceAsStream("/lyric3d_colors.json")) {
            if (is != null) {
                String json = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                // 逐个 { ... } 对象解析（跳过最外层 presets 数组对象）
                java.util.regex.Matcher obj = java.util.regex.Pattern
                        .compile("\\{([^{}]*)\\}").matcher(json);
                while (obj.find()) {
                    String body = obj.group(1);
                    String name = jsonField(body, "name");
                    String dark = jsonField(body, "highlightDark");
                    String bright = jsonField(body, "highlightBright");
                    String glow = jsonField(body, "glow");
                    if (name != null && dark != null && bright != null && glow != null) {
                        m.put(name, new String[]{dark, bright, glow});
                    }
                }
            }
        } catch (Exception e) {
            System.err.println("[3D] 读取配色 JSON 失败: " + e);
        }
        String[] def3d = {theme("d3Dark"), theme("d3Bright"), theme("d3Glow")};
        if (m.isEmpty()) {
            m.put("青蓝（默认）", def3d);
        } else if (!m.containsKey("青蓝（默认）")) {
            // 保证默认项一定存在，否则老配置读不到值
            LinkedHashMap<String, String[]> ordered = new LinkedHashMap<>();
            ordered.put("青蓝（默认）", def3d);
            ordered.putAll(m);
            m = ordered;
        }
        return Collections.unmodifiableMap(m);
    }

    /** 从单个 JSON 对象片段里取字符串字段值（极简，匹配 "key" : "value"） */
    private static String jsonField(String body, String key) {
        java.util.regex.Matcher mm = java.util.regex.Pattern
                .compile("\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]*)\"")
                .matcher(body);
        return mm.find() ? mm.group(1) : null;
    }

    private static Color NAV_BG_HOVER = Color.web(themeOr("navActiveBg", "white"), 0.15);
    private static Color NAV_TEXT_ACTIVE = Color.web(themeOr("navActiveText", "textActive"));
    private static Color NAV_TEXT_INACTIVE = Color.web(themeOr("navInactiveText", "textInactive"));
    private static final int WIN_BTN_SIZE = 32;

    // ===== 顶栏磨砂玻璃（颗粒纹理，保持原样）=====
    /**
     * 生成磨砂颗粒纹理。JavaFX 没有 CSS 的 backdrop-filter，无法真正模糊背后的内容，
     * 所以磨砂感只能靠"降低不透明度 + 细颗粒"来模拟。
     * 做成 64×64 小图后由 BackgroundImage 以 REPEAT 平铺，不必随窗口尺寸重新生成。
     * 颗粒取接近白的明暗抖动（而非中灰），只会加一层轻微磨砂质感，不会把蓝色压灰。
     * 按 alpha 缓存：拖动滑块时同一档位直接复用，不重复生成。
     */
    private static Image frostCache = null;
    private static int frostCacheAlpha = -1;

    private static Image frostNoise(int alpha) {
        if (frostCache != null && frostCacheAlpha == alpha) return frostCache;
        int size = 64;
        WritableImage img = new WritableImage(size, size);
        PixelWriter pw = img.getPixelWriter();
        java.util.Random rnd = new java.util.Random(20240607L);   // 固定种子：每次启动纹理一致
        int a = Math.max(0, Math.min(255, alpha));
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (a == 0) { pw.setArgb(x, y, 0); continue; }
                int v = 196 + rnd.nextInt(60) - 30;                // 接近白的高频明暗抖动
                // setArgb 只接受打包好的 ARGB：高位 alpha，低 24 位 RGB
                pw.setArgb(x, y, (a << 24) | (v << 16) | (v << 8) | v);
            }
        }
        frostCache = img;
        frostCacheAlpha = a;
        return img;
    }

    private static final Object[][] SONGS = {
            {"plain bmusic player", "badyaoo", "0:00", 0.00},
    };

    private int currentIndex = 0;
    private final double[] dragOffset = {0, 0};
    private final double[] rs = {0, 0}, ss = {0, 0}, sp = {0, 0};
    private String titleBarMode = "";

    // ==================== 数据结构 ====================
    public static class FavFolder {
        public final long id;
        public final String title;
        public final int count;
        /** true = 追更的视频合集（内容走 /x/space/fav/season/list），false = 收藏夹（内容走 /x/v3/fav/resource/list） */
        public final boolean season;

        public FavFolder(long id, String title, int count, boolean season) {
            this.id = id;
            this.title = title;
            this.count = count;
            this.season = season;
        }

        /**
         * 必须按 id+season 判断相等：folderVideoCache 用 FavFolder 作 key，
         * 且 renderFavVideos 用 folder.equals(lastSelectedFolder) 决定是否同步到播放页。
         * 启动恢复时重建的 FavFolder 与歌单页后来加载的是不同对象，
         * 若不重写会导致缓存不命中、同一收藏夹被重复拉取。
         */
        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof FavFolder)) return false;
            FavFolder f = (FavFolder) o;
            return id == f.id && season == f.season;
        }

        @Override
        public int hashCode() {
            return 31 * Long.hashCode(id) + Boolean.hashCode(season);
        }

        @Override
        public String toString() {
            return (season ? "合集 · " : "") + title + " (" + count + ")";
        }
    }

    public static class FavVideo {
        public final String bvid;
        public String upName;   // 可变：缺作者时由元数据补齐
        public String title;
        public int duration;    // 本地歌曲第一次播放后由 MediaPlayer 回报真实时长
        /** 非空 = 本地歌曲（拖进歌单的音频文件），bvid 用 "local:绝对路径" 作唯一键 */
        public final File localFile;

        public FavVideo(String bvid, String title, String upName, int duration) {
            this(bvid, title, upName, duration, null);
        }

        private FavVideo(String bvid, String title, String upName, int duration, File localFile) {
            this.bvid = bvid;
            this.title = title;
            this.upName = upName;
            this.duration = duration;
            this.localFile = localFile;
        }

        /** 本地音频文件 → 歌单条目（标题取文件名去扩展名） */
        public static FavVideo local(File f) {
            String name = f.getName();
            int dot = name.lastIndexOf('.');
            String title = dot > 0 ? name.substring(0, dot) : name;
            return new FavVideo("local:" + f.getAbsolutePath(), title, "本地音乐", 0, f);
        }

        public boolean isLocal() {
            return localFile != null;
        }

        public String durationStr() {
            if (duration <= 0) return isLocal() ? "--:--" : "0:00";
            int m = duration / 60, s = duration % 60;
            return m + ":" + (s < 10 ? "0" + s : s);
        }
    }

    /** 本地歌单：拖入文件夹/歌曲创建，内容只存在本机（local_playlists.txt），与 B 站无关 */
    public static class LocalPlaylist {
        public String name;
        public final List<FavVideo> songs = new ArrayList<>();

        public LocalPlaylist(String name) {
            this.name = name;
        }

        @Override
        public String toString() {
            return name + " (" + songs.size() + ")";
        }
    }

    public static class BangumiItem {
        public final long seasonId;
        public final String title, cover, badge;
        public final int type; // 1=追番 2=追剧

        public BangumiItem(long seasonId, String title, String cover, String badge, int type) {
            this.seasonId = seasonId;
            this.title = title;
            this.cover = cover;
            this.badge = badge;
            this.type = type;
        }

        @Override
        public String toString() {
            return title;
        }
    }

    @Override
    public void start(Stage stage) {
        primaryStage = stage;
        appInstance = this;                 // 记下本实例，供 IPC 线程激活窗口
        startIpcServer();                   // 监听本地端口：第二个实例连上来就显示窗口
        LyricRendererFX.setMainStage(primaryStage);   // 供 3D 歌词悬浮窗转发滚轮事件给主窗口
        // 设置软件图标（窗口左上角 + 任务栏）
        try (java.io.InputStream icoIs = getClass().getResourceAsStream("/app_icon.png")) {
            if (icoIs != null) {
                stage.getIcons().add(new javafx.scene.image.Image(icoIs));
            }
        } catch (Exception ex) {
            System.err.println("[icon] 加载 app_icon.png 失败: " + ex);
        }
        loadSettings();   // 先读设置（含自定义字体路径）
        loadLocalPlaylists();   // 本地歌单（拖入创建的）
        initHotkeys();    // 初始化全局快捷键（Windows 下安装钩子）
        // 加载嵌入字体 Computer Modern Italic（cmunit.otf，自由字体）；失败则回退系统字体
        try (java.io.InputStream fontIs = getClass().getResourceAsStream("/fonts/cmunit.otf")) {
            if (fontIs != null) {
                Font f = Font.loadFont(fontIs, 12);
                if (f != null) EMBEDDED_CM_FAMILY = f.getFamily();
            }
        } catch (Exception ex) {
            System.err.println("[fonts] 加载 Computer Modern Italic 失败: " + ex);
        }
        if (EMBEDDED_CM_FAMILY == null)
            System.out.println("[fonts] Computer Modern Italic 未加载（资源缺失），该选项将回退到系统字体");
        else
            System.out.println("[fonts] Computer Modern Italic 已加载，族名=" + EMBEDDED_CM_FAMILY);
        // 注意：拖入字体的重新加载已移到 Scene 创建之后（见下方 stage.setScene 之后），
        // 以确保 JavaFX 字体子系统完全就绪，避免"重启后字体未注册、3D 歌词回退到默认字体"。
        biliCookie = loadCookie();
        if (biliCookie != null) {
            BiliAudioFetcher.setCookie(biliCookie);
            // 歌词服务复用同一份登录态（原先此处是硬编码 SESSDATA，已移除）
            BiliUidLyricService.setCookie(biliCookie);
            System.out.println("[PlayerApp] 已从本地恢复 B 站登录态");
        }

        // 初始化音频播放器
        audioPlayer = new BiliAudioPlayer();
        // 不再向 Folia 同步播放/暂停/进度：主播放器除曲目外与 Folia 互不影响
        audioPlayer.setCallback(new BiliAudioPlayer.PlayCallback() {
            @Override
            public void onPlaying() {
                Platform.runLater(() -> {
                    // BiliAudioPlayer 每次新建 MediaPlayer 时音量会被重置为 1.0，这里统一套用设置音量
                    if (audioPlayer != null) audioPlayer.setVolume(defaultVolume / 100.0);
                    // 恢复上次播放但要求暂停态（自动播放关闭）：就绪后立刻暂停，进度为 0
                    if (pauseOnReady) {
                        pauseOnReady = false;
                        audioPlayer.pause();
                        setPlayIcon(false);
                        if (lyricView != null) lyricView.pause();
                        return;
                    }
                    setPlayIcon(true);
                    if (lyricView != null) lyricView.start();
                    prefetchNext();   // 歌曲真正在放、带宽空闲时预取下一首，切歌几乎无加载延迟
                });
            }

            @Override
            public void onPaused() {
                Platform.runLater(() -> {
                    setPlayIcon(false);
                    if (lyricView != null) lyricView.pause();
                });
            }

            @Override
            public void onResumed() {
                Platform.runLater(() -> {
                    setPlayIcon(true);
                    if (lyricView != null) lyricView.start();
                });
            }

            @Override
            public void onStopped() {
                Platform.runLater(() -> {
                    // 主动 stop() 会把 BiliAudioPlayer 内部的 currentBvid 置空；
                    // 自然播放结束（onEndOfMedia）不会清空。据此区分「播完了」和「用户停止」。
                    if (audioPlayer != null && audioPlayer.getCurrentBvid() == null) {
                        setPlayIcon(false);
                        if (lyricView != null) lyricView.stop();
                        return;
                    }
                    handlePlaybackFinished();
                });
            }

            @Override
            public void onError(String msg) {
                Platform.runLater(() -> {
                    setPlayIcon(false);
                    leftTime.setText("播放失败");
                });
            }

            @Override
            public void onProgress(double cur, double total) {
                Platform.runLater(() -> {
                    lastKnownTotal = total;
                    lastProgressMs = cur;
                    // 本地歌曲：第一次播完拿到真实时长后记到条目上，歌单里就不再显示 --:--
                    if (currentFavVideo != null && currentFavVideo.isLocal()
                            && currentFavVideo.duration <= 0 && total > 0) {
                        currentFavVideo.duration = (int) Math.round(total / 1000.0);
                    }
                    // 拖动进度条期间，歌词与进度条由拖动监听实时驱动，这里不回写，
                    // 否则 onProgress 携带的"实际播放位置"会把歌词覆盖回拖动前的位置。
                    if (!seeking) {
                        if (useLyricRendererFX && LyricRendererFX.isShowing()) {
                            LyricRendererFX.setProgress(cur / 1000.0);
                        }
                        // Folia 全屏歌词进度同步
                        syncFoliaProgress(cur / 1000.0);
                        // 用音频的真实播放位置驱动歌词，保证同步（单位：毫秒）
                        if (lyricView != null) lyricView.updateMillis(cur);
                        if (total > 0) {
                            progressSlider.setMax(total);
                            progressSlider.setValue(cur);
                        } else {
                            progressSlider.setValue(0);
                        }
                        leftTime.setText(formatTime(cur) + " / " + (total > 0 ? formatTime(total) : "--:--"));
                    }
                });
            }
        });
        if (biliCookie != null) audioPlayer.setCookie(biliCookie);

        // root 必须是 BorderPane：页面切换（switchPage）依赖 getCenter()/setCenter()
        root = new BorderPane();
        // 磨砂玻璃的关键：root 背景必须透明。舞台是 TRANSPARENT，后面不画不透明物，
        // 顶栏的半透明蓝才能实时透出桌面（与歌词悬浮窗同一逻辑）。
        // 圆角仍由 rootClip 裁出，投影由外层 windowRoot 的 DropShadow 提供。
        refreshRootGlass();

        // 裁剪矩形提为字段：外观设置的"圆角半径"需要实时改它的圆角
        rootClip = new Rectangle(INIT_W, INIT_H);
        rootClip.setArcWidth(windowCornerRadius * 2);
        rootClip.setArcHeight(windowCornerRadius * 2);
        root.setClip(rootClip);
        root.widthProperty().addListener((o, ov, nv) -> rootClip.setWidth(nv.doubleValue()));
        root.heightProperty().addListener((o, ov, nv) -> rootClip.setHeight(nv.doubleValue()));

        Label pageTitle = new Label("播放");
        BorderPane titleBar = buildTitleBar(stage, pageTitle);

        mainContentCache = createMainContent();
        // 中心容器：底层固定白底（背景恒为白）+ 中间可左右平移的淡蓝层 + 上层透明页面
        centerWhiteBg = new Region();
        centerWhiteBg.setMouseTransparent(true);
        centerWhiteBg.setStyle("-fx-background-color:" + C_PANEL + ";");
        centerWhiteBg.setOpacity(whiteBgOpacity / 100.0);   // 初始即按白色底不透明度字段生效
        bgBlue = new Region();
        bgBlue.setMouseTransparent(true);
        bgBlue.setTranslateX(0);            // 先置 0，首次布局后由 alignBgBlueToSidebar 对齐到右侧歌词列
        // 初始透明度即按浅蓝背景不透明度字段生效（设置里调低后进入播放页也直接是淡蓝，而非满蓝）
        bgBlue.setOpacity(blueTargetOpacity(0));
        applyBgBlueFrost();                 // 设渐变底 + 磨砂颗粒；强度随「磨砂颗粒强度」滑块实时变
        // 自定义背景图层：压在淡蓝层之上、页面之下，铺满内容区（PCL 风格）
        bgImageCanvas = new Canvas();
        bgImageLayer = new Pane(bgImageCanvas);
        bgImageLayer.setMouseTransparent(true);
        bgImageLayer.setVisible(false);
        // 模糊时画布会比可视区大一圈（四周留出余量供采样），这里裁掉溢出部分
        Rectangle bgClip = new Rectangle();
        bgClip.widthProperty().bind(bgImageLayer.widthProperty());
        bgClip.heightProperty().bind(bgImageLayer.heightProperty());
        bgImageLayer.setClip(bgClip);
        // 窗口缩放时按新尺寸重画（cover 裁切依赖实际宽高，不能靠百分比背景）
        bgImageLayer.widthProperty().addListener((o, ov, nv) -> drawBackgroundImage());
        bgImageLayer.heightProperty().addListener((o, ov, nv) -> drawBackgroundImage());
        centerStack = new StackPane(centerWhiteBg, bgImageLayer, bgBlue);
        centerStack.setBackground(Background.EMPTY);
        ScrollPane mainScroll = wrapInScroll(mainContentCache, false);
        // 播放页是自适应布局（封面/列表都跟着窗口缩放），不需要滚动条；
        // 留着 AS_NEEDED 会在窗口变小时冒出一条灰条，还会挤得内容左右错位
        mainScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        centerStack.getChildren().add(mainScroll);
        currentCenterPage = mainScroll;
        // BorderPane 布局：标题栏占顶部，内容区在下方（无需再用 padding 让位）
        root.setTop(titleBar);
        root.setCenter(centerStack);

        setupTitleBarInteraction(stage, titleBar);
        setupEdgeResize(stage, root, titleBar);
        // 播放页局部毛玻璃：窗口尺寸变化（含首次布局）时重算模糊区域
        root.widthProperty().addListener((o, ov, nv) -> updateCardBlur());
        root.heightProperty().addListener((o, ov, nv) -> updateCardBlur());
        // 窗口宽度变化（拖动边缘缩放）时，淡蓝层要跟着左侧栏重新对齐：
        // 它的落点是 -(窗口宽-侧栏宽)，原本只在切页时算一次，缩放后蓝色带会停在旧位置，
        // 与左侧栏错位、看着像背景在漂。
        root.widthProperty().addListener((o, ov, nv) -> {
            alignBgBlueToSidebar();
            // 布局完成后再按真实视口对齐一次（播放页要按右列真实起点落位）
            Platform.runLater(this::alignBgBlueToSidebar);
        });
        // 内容区自身宽度变化时同步蓝层（root 宽变化与 centerStack 落位不在同一帧，只跟 root 会慢一拍）
        centerStack.widthProperty().addListener((o, ov, nv) -> alignBgBlueToSidebar());
        // 大窗口下主要文字适当放大；拖拽缩放时去抖，避免每帧重排字体
        uiScaleDebounce = new PauseTransition(Duration.millis(140));
        uiScaleDebounce.setOnFinished(e -> updateResponsiveFontScale());
        root.widthProperty().addListener((o, ov, nv) -> uiScaleDebounce.playFromStart());
        root.heightProperty().addListener((o, ov, nv) -> uiScaleDebounce.playFromStart());

        // 窗口投影：用一个比面板大一圈、四周留透明边距的透明外层容器承载 DropShadow。
        // 阴影挂在外层（不被 root 自身的圆角 clip 裁掉），按 root 的圆角轮廓生成，呈正常软件那种柔和投影。
        StackPane windowRoot = new StackPane(root);
        windowRoot.setPadding(new Insets(SHADOW_M));
        windowRoot.setStyle("-fx-background-color:transparent;");
        windowRoot.setEffect(new DropShadow(20, 0, 8, Color.rgb(0, 0, 0, 0.30)));
        Scene scene = new Scene(windowRoot, INIT_W + 2 * SHADOW_M, INIT_H + 2 * SHADOW_M);
        scene.setFill(Color.TRANSPARENT);
        // 剪辑器快捷键：全局只挂一次，剪辑面板不在场景里时 handler 自己会忽略
        scene.addEventFilter(KeyEvent.KEY_PRESSED, this::handleClipShortcut);
        // 启动动画（参考鸿蒙开机：光环聚拢 + 呼吸扩散），盖在内容上，播完自动让位
        Node startupSplash = buildStartupSplash();
        windowRoot.getChildren().add(startupSplash);
        // 拖入音频的提示层（默认隐藏、不挡鼠标）
        dropOverlay = buildDropOverlay();
        windowRoot.getChildren().add(dropOverlay);
        // 拖入文件夹 / 歌曲：自动新建本地歌单 / 加入当前本地歌单（只改本地记录）
        windowRoot.addEventHandler(DragEvent.DRAG_OVER, this::handleAudioDragOver);
        windowRoot.addEventHandler(DragEvent.DRAG_EXITED, e -> showDropOverlay(false));
        windowRoot.addEventHandler(DragEvent.DRAG_DROPPED, this::handleAudioDrop);

        try {
            scene.getStylesheets().add(getClass().getResource("/scrollbar.css").toExternalForm());
        } catch (Exception e) {
            System.err.println("[warn] scrollbar.css 未找到");
        }
        try {
            scene.getStylesheets().add(getClass().getResource("/combobox.css").toExternalForm());
        } catch (Exception e) {
            System.err.println("[warn] combobox.css 未找到");
        }
        try {
            scene.getStylesheets().add(getClass().getResource("/pcl_style.css").toExternalForm());
        } catch (Exception e) {
            System.err.println("[warn] pcl_style.css 未找到");
        }
        // 启动时也要注入动态主题样式表：否则上次选的是暗色主题，静态 CSS 里的浅色卡片会一直生效
        applyDynamicThemeCss();
        // 启动时应用自定义背景图：目录里有多张就随机选一张（需在 Scene 建好之后）
        new File(BG_DIR).mkdirs();   // 背景图目录：先建好，用户直接往里丢图片
        applyBackgroundFromDisk(true);

        stage.initStyle(StageStyle.TRANSPARENT);
        stage.setScene(scene);
        stage.setTitle("plain bmusic player");
        stage.setResizable(false);
        // ===== 重新加载之前拖入的自定义字体（必须在 Scene 创建之后，确保字体子系统就绪）=====
        // 用实际加载到的真实 family 名回写 lyricFontCN/EN：万一重启后 JVM 字体环境变了、
        // 注册到的 family 名与存储名不一致，这里自动纠正，否则 LyricRendererFX 的 Font.font(fam)
        // 会静默回退到默认字体 → 看起来"没记住字体"。
        String realCnFam = reloadCustomFont("CN", lyricFontCNPath, lyricFontCN);
        if (realCnFam != null && !realCnFam.equals(lyricFontCN)) { lyricFontCN = realCnFam; saveSettings(); }
        String realEnFam = reloadCustomFont("EN", lyricFontENPath, lyricFontEN);
        if (realEnFam != null && !realEnFam.equals(lyricFontEN)) { lyricFontEN = realEnFam; saveSettings(); }
        // 外观设置：窗口不透明度（用 stage 而非 root，避免与启动淡入动画互相覆盖）
        stage.setOpacity(windowOpacity / 100.0);

        // 关闭主窗口：若系统托盘可用则最小化到托盘（不退出），否则直接落盘退出。
        // 再用 JVM 停机钩子兜底（Alt+F4 / 系统关机等路径）。
        // 关键：关闭窗口只是"隐藏"，不要让 JavaFX 在"最后一个可见窗口消失"时自动退出，
        // 否则隐藏到托盘后运行时被关掉、托盘图标变死；退出改由托盘菜单 trayExit() 显式控制。
        Platform.setImplicitExit(false);
        setupSystemTray();
        stage.setOnCloseRequest(e -> {
            if (trayAvailable && !trayExit) {
                e.consume();          // 拦截关闭，改为最小化到托盘（后台运行）
                hideToTray();
            } else {
                savePlaylistStateOnExit();
                Platform.exit();      // 无托盘时真正退出（implicitExit 已关，需显式退出）
            }
        });
        stage.setOnHiding(e -> {
            // 最小化到托盘时不要落盘（状态未变，且避免提前置 exitStateSaved）；
            // 真正的退出（托盘菜单退出 / OS 关机）才保存
            if (!(trayAvailable && !trayExit)) savePlaylistStateOnExit();
        });
        Runtime.getRuntime().addShutdownHook(new Thread(this::savePlaylistStateOnExit));

        root.setOpacity(0);
        stage.show();
        playStartupSplash(startupSplash);   // 启动动画：约 2.2s 播完，先于网络/歌单加载收尾
        // 首帧布局后再对齐一次蓝层：播放页的蓝只铺右侧歌词列，避免启动瞬间先铺满整屏
        Platform.runLater(this::alignBgBlueToSidebar);
        // 首帧按实际窗口大小定一次字号倍率（大窗口放大主要文字）
        Platform.runLater(this::updateResponsiveFontScale);

        // ===== 首次启动免责声明 =====
        if (!disclaimerShown) {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            alert.setTitle("免责声明");
            alert.setHeaderText("plain bmusic player");
            alert.setContentText(
                "本程序仅供学习与研究参考，请勿用于任何商业用途。\n\n" +
                "程序仅播放您在 B 站已收藏/关注的合法内容，\n" +
                "请遵守相关法律法规及 B 站用户协议。\n\n" +
                "如需支持正版音乐，请使用 B 站官方客户端或合作音乐平台。"
            );
            alert.getButtonTypes().setAll(ButtonType.CLOSE);
            alert.initOwner(primaryStage);
            alert.setResizable(false);
            alert.showAndWait();
            disclaimerShown = true;
            saveSettings();
        }

        // 首次布局完成后应用播放页局部毛玻璃
        Platform.runLater(() -> updateCardBlur());

        if (biliCookie != null) loadAvatar(biliCookie);

        FadeTransition ft = new FadeTransition(Duration.millis(280), root);
        ft.setFromValue(0);
        ft.setToValue(1);
        ft.play();

        Platform.runLater(() -> positionIndicatorToSelected());

        // 恢复播放设置，开启「自动播放」时续播上次的歌
        Platform.runLater(this::restorePlaybackSettings);
    }

    /**
     * 启动恢复：直接按 BV 号恢复，不等歌单加载。
     * 歌单是异步拉取的，刚进程序时必然还没就绪，所以这里只靠持久化的 BV 号，
     * 标题/UP 主/时长再用 view 接口单独补（列表加载完前 UI 就能显示完整信息）。
     * 进度不保存：始终从头开始。
     */
    private void restorePlaybackSettings() {
        if (audioPlayer == null) return;
        audioPlayer.setVolume(defaultVolume / 100.0);
        audioPlayer.setHighQuality(highAudioQuality);
        applyPlayPageDisplay();

        // 启动时自动加载上次播放所在的收藏夹，让播放页列表直接有内容（并支持连播）
        restoreLastFolder();

        // 上次播的是本地歌曲：直接在本地歌单里找到它播放，不走 B 站接口
        if (lastPlayedBvid != null && lastPlayedBvid.startsWith("local:")) {
            FavVideo lv = findLocalSong(lastPlayedBvid);
            if (lv != null && lv.localFile != null && lv.localFile.exists()) {
                LocalPlaylist pl = localPlaylistOf(lv);
                if (pl != null) {
                    playingQueue = pl.songs;
                    localPlayingSongs = pl.songs;
                    syncedVideos = pl.songs;
                    syncedFolderTitle = pl.name;
                    lastLocalPlaylist = pl;
                    lastFavTab = 3;
                }
                playTrack(lv);
                pauseOnReady = !autoPlayOnStartup;   // 自动播放关闭时：媒体就绪后立刻暂停
                return;
            }
            lastPlayedBvid = null;
        }

        if (lastPlayedBvid == null) return;

        final String bvid = lastPlayedBvid;
        currentBvid = bvid;
        System.out.println("[settings] 恢复上次播放: " + bvid + "（自动播放=" + autoPlayOnStartup + "）");

        // 先用 BV 号占位，元信息拉到后回填
        applyLeftTitle(bvid, bvid);
        currentFavVideo = null;
        leftArtist.setText("加载中...");
        leftTime.setText("0:00 / --:--");
        progressSlider.setMax(1);
        progressSlider.setValue(0);
        lastKnownTotal = 0;
        setPlayIcon(false);
        loadAndSetCover(bvid);

        // 自动播放关闭时：仍然加载这首歌，但媒体就绪后立刻暂停，
        // 这样点击播放键能直接续播，不用重新走一遍解析下载
        pauseOnReady = !autoPlayOnStartup;
        audioPlayer.playBvid(bvid);

        new Thread(() -> {
            FavVideo meta = fetchVideoMeta(bvid);
            Platform.runLater(() -> {
                if (!bvid.equals(currentBvid)) return; // 期间用户已切歌则不要覆盖
                if (meta != null) {
                    applyLeftTitle(bvid, meta.title);
                    currentFavVideo = null;
                    leftArtist.setText(meta.upName);
                    leftTime.setText("0:00 / " + meta.durationStr());
                } else {
                    leftArtist.setText("B 站视频");
                }
                // 标题是异步拿到的，歌词只能在这里触发，早了会拿 BV 号去搜
                loadLyricForCurrent();
            });
        }).start();
    }

    /**
     * 启动时自动加载上次播放所在的收藏夹并填充播放页列表。
     * 歌单页是懒加载的，不这样做播放页会一直显示"请先在「歌单」页选择收藏夹"，
     * 且播完一首后 getCurrentPlaylist() 拿不到列表、连播失效。
     */
    private void restoreLastFolder() {
        if (lastFolderId <= 0) return;
        if (biliCookie == null || biliCookie.isEmpty()) {
            System.out.println("[restore] 未登录，跳过自动加载收藏夹");
            return;
        }
        final FavFolder folder = new FavFolder(lastFolderId,
                lastFolderTitle != null ? lastFolderTitle : "收藏夹", lastFolderCount, lastFolderSeason);

        new Thread(() -> {
            // 校验登录态：cookie 过期时拿不到 mid，直接跳过
            long mid = fetchUserMid(biliCookie);
            if (mid == 0) {
                System.out.println("[restore] cookie 已失效，跳过自动加载收藏夹");
                return;
            }
            // 复用列表加载逻辑：普通收藏夹走 resource/list，追更合集走 season/list
            List<FavVideo> videos = folder.season
                    ? fetchSeasonContents(biliCookie, folder.id, null)
                    : fetchFavResources(biliCookie, folder.id, null);

            Platform.runLater(() -> {
                if (videos.isEmpty()) {
                    System.out.println("[restore] 收藏夹加载为空，保持原状");
                    return;
                }
                // 若期间用户已在歌单页手动选过收藏夹，则不要覆盖
                if (lastSelectedFolder != null && !lastSelectedFolder.equals(folder)) return;

                lastSelectedFolder = folder;
                folderVideoCache.put(folder, videos);
                syncedVideos = videos;
                syncedFolderTitle = folder.title;
                favCache.put((folder.season ? "S" : "F") + folder.id, videos);
                System.out.println("[restore] 已自动加载收藏夹「" + folder.title + "」" + videos.size() + " 首");

                // 只在仍停留在播放页时重建列表，避免把用户正在看的其它页面顶掉
                if (listContainer != null && playlistScroll != null
                        && root != null && isOnPlayerPage()) {
                    fillPlaylistInto(listContainer, playlistScroll);
                    refreshRightPlaylistSelection();
                    scrollPlaylistToCurrent();   // 列表刚建好，滚到自动播放的那首
                }
            });
        }).start();
    }

    /** 用 view 接口按 BV 号补出标题/UP 主/时长，仅用于启动恢复 UI */
    private FavVideo fetchVideoMeta(String bvid) {
        try {
            URL url = new URL("https://api.bilibili.com/x/web-interface/view?bvid=" + bvid);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            // 必须设超时：否则网络抖动时会把「加载中...」永远挂住
            conn.setConnectTimeout(8_000);
            conn.setReadTimeout(20_000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
            conn.setRequestProperty("Referer", "https://www.bilibili.com/");
            if (biliCookie != null && !biliCookie.isEmpty()) conn.setRequestProperty("Cookie", biliCookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            String json = sb.toString();
            if (!json.contains("\"code\":0")) return null;
            // 只看 pages 之前的部分，避免匹配到分 P 的 part 等同名字段
            int pagesIdx = json.indexOf("\"pages\"");
            String head = pagesIdx > 0 ? json.substring(0, pagesIdx) : json;
            String title = findString(head, "title");
            int duration = findInt(head, "\"duration\"");
            String up = "";
            int ownerIdx = head.indexOf("\"owner\"");
            if (ownerIdx >= 0) up = findString(head.substring(ownerIdx), "\"name\"");
            if (title == null || title.isEmpty()) title = bvid;
            if (up == null) up = "";
            return new FavVideo(bvid, unescapeAndCleanTitle(title), up, duration);
        } catch (Exception e) {
            System.out.println("[restore] 获取视频信息失败 " + bvid + ": " + e.getMessage());
            return null;
        }
    }

    // ==================== 标题栏 ====================
    private BorderPane buildTitleBar(Stage stage, Label pageTitle) {
        BorderPane bar = new BorderPane();
        titleBar = bar;                          // 供外观设置实时调整磨砂参数
        bar.setStyle("-fx-padding:8 12;");
        bar.setPrefHeight(52);
        bar.setPickOnBounds(true);
        // 磨砂玻璃：半透明蓝 + 磨砂颗粒。背后是透明的 root 与 TRANSPARENT 舞台，
        // 所以桌面颜色会实时透进来（与歌词悬浮窗同一套逻辑，不需要截图）
        applyTitleBarFrost();

        boolean loggedIn = biliCookie != null;
        avatarPlaceholder = new Label(loggedIn ? "V" : "U");
        avatarPlaceholder.setPrefSize(32, 32);
        avatarPlaceholder.setAlignment(Pos.CENTER);
        avatarPlaceholder.setStyle("-fx-background-color:" + (loggedIn ? theme("avatarOnline") : theme("avatarOffline")) + ";-fx-background-radius:50%;-fx-text-fill:white;-fx-font-size:16px;-fx-font-weight:bold;");

        avatarImg = new ImageView();
        avatarImg.setFitWidth(32);
        avatarImg.setFitHeight(32);
        avatarImg.setPreserveRatio(true);
        avatarImg.setSmooth(true);
        avatarImg.setVisible(false);

        avatarContainer = new StackPane(avatarPlaceholder, avatarImg);
        avatarContainer.setPrefSize(32, 32);
        avatarContainer.setMaxSize(32, 32);
        avatarContainer.setAlignment(Pos.CENTER);
        avatarContainer.setStyle("-fx-cursor:hand;");
        // 圆形裁剪挂到容器上，圆心恒等于容器中心，避免头像被切歪
        Circle avatarClip = new Circle(16, 16, 16);
        avatarContainer.setClip(avatarClip);
        avatarContainer.setOnMouseClicked(e -> openBiliLogin());

        StackPane leftBox = new StackPane(avatarContainer);
        leftBox.setMinWidth(48);
        leftBox.setAlignment(Pos.CENTER_LEFT);
        bar.setLeft(leftBox);

        ToggleGroup navGroup = new ToggleGroup();
        navGroup.selectedToggleProperty().addListener((obs, oldT, newT) -> {
            if (!(newT instanceof Toggle t)) return;
            Object ud = t.getUserData();
            if (!(ud instanceof Integer)) return;
            int idx = (Integer) ud;
            pendingNavIndex = idx;
            animateIndicatorTo(idx);
            switch (idx) {
                case 0:
                    pageTitle.setText("播放");
                    // 播放页只构建一次并缓存：反复切回不会再 new LyricView() / 重建设置面板，
                    // 否则重建的浮动设置窗口会指向旧的面板实例，导致来源列表不刷新、偏移调不动。
                    if (mainContentCache == null) mainContentCache = createMainContent();
                    if (!isOnPlayerPage()) {
                        switchPage(mainContentCache);
                    } else {
                        syncLeftPlayerFromState();
                        // 列表数据可能已过期（用户在歌单页换了收藏夹）：数据源变了就重建一次
                        if (listContainer != null && playlistScroll != null
                                && getCurrentPlaylist() != playlistData) {
                            fillPlaylistInto(listContainer, playlistScroll);
                            scrollPlaylistToCurrent();   // 重建后把当前播放的歌滚到可视区
                        }
                        refreshRightPlaylistSelection();
                    }
                    applyPlayPageDisplay();   // 确保显示模式/歌词状态与最新设置一致
                    break;
                case 1:
                    pageTitle.setText("歌单");
                    switchPage(createFavPage());
                    break;
                case 2:
                    pageTitle.setText("搜索");
                    if (searchPageCache == null) searchPageCache = createSearchPage();
                    switchPage(searchPageCache);
                    break;
                case 3:
                    pageTitle.setText("设置");
                    switchPage(createSettingsPage());
                    break;
            }
        });

        tabBox = new HBox(20);
        tabBox.setAlignment(Pos.CENTER);
        String[] tabNames = {"播放", "歌单", "搜索", "设置"};
        for (int i = 0; i < tabNames.length; i++) {
            NavButton nb = new NavButton(tabNames[i], i == 0);
            nb.getToggle().setToggleGroup(navGroup);
            nb.getToggle().setUserData(i);
            if (i == 0) playNavButton = nb;
            navButtons.add(nb);
            tabBox.getChildren().add(nb);
        }

        tabIndicator = new Region();
        tabIndicator.setPrefHeight(3);
        tabIndicator.setMaxHeight(3);
        tabIndicator.setStyle("-fx-background-color:white;-fx-background-radius:1.5px;");
        tabIndicator.setMouseTransparent(true);
        tabIndicator.setManaged(false);
        tabIndicator.setLayoutX(0);
        tabIndicator.setLayoutY(0);
        tabIndicator.setPrefWidth(0);

        StackPane navStack = new StackPane();
        navStack.setAlignment(Pos.CENTER);
        navStack.setMaxWidth(Double.MAX_VALUE);
        navStack.setPickOnBounds(false);
        navStack.getChildren().addAll(tabBox, tabIndicator);

        bar.setCenter(navStack);
        // 窗口缩放/字号变化后导航项位置会变，指示条要重新贴齐（动画进行中不抢，等它跑完）
        tabBox.layoutBoundsProperty().addListener((o, ov, nv) -> {
            if (tabIndicatorTL != null && tabIndicatorTL.getStatus() == Animation.Status.RUNNING) return;
            positionIndicatorToSelected();
        });

        HBox winBtns = new HBox(8);
        winBtns.setAlignment(Pos.CENTER_RIGHT);
        Button minBtn = new Button("−"), closeBtn = new Button("×");
        styleWindowButton(minBtn, 20);
        styleWindowButton(closeBtn, 24);
        minBtn.setOnAction(e -> stage.setIconified(true));
        // 托盘可用时，应用内关闭按钮也走"最小化到托盘"（保持 JavaFX 工具包存活，否则托盘会变死），
        // 托盘不可用（或已选择退出）才真正关闭退出
        closeBtn.setOnAction(e -> {
            if (trayAvailable && !trayExit) {
                hideToTray();
            } else {
                savePlaylistStateOnExit();
                Platform.exit();
            }
        });
        winBtns.getChildren().addAll(minBtn, closeBtn);
        bar.setRight(winBtns);
        BorderPane.setAlignment(winBtns, Pos.CENTER_RIGHT);
        return bar;
    }

    // ==================== 选项卡滑动指示器 ====================

    private void positionIndicatorToSelected() {
        if (tabBox == null || tabIndicator == null || navButtons.isEmpty()) return;
        for (int i = 0; i < navButtons.size(); i++) {
            if (navButtons.get(i).getToggle().isSelected()) {
                layoutIndicatorAt(i, false);
                return;
            }
        }
        layoutIndicatorAt(0, false);
    }

    private void animateIndicatorTo(int index) {
        layoutIndicatorAt(index, true);
    }

    private void layoutIndicatorAt(int index, boolean animated) {
        if (tabBox == null || tabIndicator == null) return;
        if (index < 0 || index >= navButtons.size()) return;

        NavButton target = navButtons.get(index);
        double targetXInBox = target.getLayoutX();
        double targetW = target.getWidth();
        double indicatorW = targetW > 0 ? targetW * 0.6 : 36;
        double indicatorX = targetXInBox + (targetW - indicatorW) / 2.0;
        double indicatorY = tabBox.getHeight() - 4;

        if (!animated) {
            tabIndicator.setLayoutX(indicatorX);
            tabIndicator.setLayoutY(indicatorY);
            tabIndicator.setPrefWidth(indicatorW);
            return;
        }

        double fromX = tabIndicator.getLayoutX();
        double fromW = tabIndicator.getPrefWidth();
        double toX = indicatorX;
        double toW = indicatorW;

        Timeline tl = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(tabIndicator.layoutXProperty(), fromX, Interpolator.EASE_BOTH),
                        new KeyValue(tabIndicator.prefWidthProperty(), fromW, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(260),
                        new KeyValue(tabIndicator.layoutXProperty(), toX, Interpolator.EASE_BOTH),
                        new KeyValue(tabIndicator.prefWidthProperty(), toW, Interpolator.EASE_BOTH))
        );
        if (tabIndicatorTL != null) tabIndicatorTL.stop();
        tabIndicatorTL = tl;
        tl.play();
    }

    // ==================== 播放页 ====================
    /** 把页面包进 ScrollPane：窗口缩小时内容可滚动，避免被 root 的圆角 clip 裁切（默认挂平滑滚动） */
    private ScrollPane wrapInScroll(Node page) {
        return wrapInScroll(page, true);
    }

    /**
     * smoothScroll=false 用于播放页：那一页是固定自适应布局、不显示滚动条，
     * 挂了捕获过滤器反而会抢走内层列表的滚轮事件。
     */
    private ScrollPane wrapInScroll(Node page, boolean smoothScroll) {
        ScrollPane sp = new ScrollPane(page);
        sp.setFitToWidth(true);
        sp.setFitToHeight(true);
        // 横向永不需要：内容都按宽度自适应，出现横向滚动条只会在缩放时"莫名"闪出来
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        sp.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-padding:0;");
        if (smoothScroll) attachSmoothVerticalScroll(sp);   // 页面级滚动也走缓动
        return sp;
    }

    /** 当前 center 是否停留在播放页（GridPane），需解包 ScrollPane */
    private boolean isOnPlayerPage() {
        return currentCenterPage instanceof ScrollPane
                && ((ScrollPane) currentCenterPage).getContent() instanceof GridPane;
    }

    private static Node pageOf(Node n) {
        return (n instanceof ScrollPane) ? ((ScrollPane) n).getContent() : n;
    }

    /** 淡蓝层落点：播放页(0)=右侧歌词列起点(0.36w)，歌单(1)/设置(3)=左侧(-0.56w)，搜索(2)=无蓝移出(-w) */
    // 左导航栏默认宽度：sidebar 的 minWidth=180 且内容不足 180，实际即 180；
    // 布局出真实宽度后优先用它，让淡蓝精确对齐侧栏右缘
    private static final double SIDEBAR_W = 180;
    private VBox favSidebarRef, settingsSidebarRef;

    private double sidebarWidthFor(int idx) {
        VBox sb = (idx == 1) ? favSidebarRef : (idx == 3) ? settingsSidebarRef : null;
        if (sb != null && sb.getWidth() > 1) return sb.getWidth();
        return SIDEBAR_W;
    }

    /** 播放页左侧（封面/控制区）的列宽占比，与 createMainContent 的列约束保持一致 */
    private static final double PLAYER_LEFT_COLUMN_RATIO = 0.36;

    private double blueTargetX(int idx, double w) {
        if (idx == 0) return playerBlueOffset(w);          // 播放页：蓝只铺右侧歌词/歌单那一列，不再包住左半屏
        if (idx == 1 || idx == 3) return -(w - sidebarWidthFor(idx)); // 歌单/设置：淡蓝仅覆盖左导航栏
        return -w;                                         // 搜索页：移出视野（同时不透明度为 0）
    }

    /** 播放页蓝层的落点：右列（歌词/歌单）起点。
     *  播放页不显示滚动条，直接按列宽占比算即可——避免缩放时读视口尺寸滞后导致蓝层与列边界差几像素。 */
    private double playerBlueOffset(double w) {
        return w * PLAYER_LEFT_COLUMN_RATIO;
    }

    /**
     * 把淡蓝层重新对齐到当前页的落点。
     * 播放页的蓝只占右侧歌词列（左缘对齐左列宽度）；歌单/设置页的蓝只盖住左侧栏那一段，落点是 -(窗口宽-侧栏宽)。
     * 拖动窗口边缘改变大小时必须重算，否则蓝色带会与内容错位（背景看着在漂）。
     */
    private void alignBgBlueToSidebar() {
        if (bgBlue == null || centerStack == null) return;
        // 切页动画进行中不抢：动画自带落点，等它跑完
        if (centerSwitchTL != null && centerSwitchTL.getStatus() == javafx.animation.Animation.Status.RUNNING) return;
        int idx = pendingNavIndex;
        if (idx != 0 && idx != 1 && idx != 3) return;     // 播放页/歌单页/设置页才需要对齐
        double w = centerStack.getWidth() > 1 ? centerStack.getWidth() : root.getWidth();
        if (w <= 1) return;
        if (idx == 0) {                                    // 播放页：蓝层左缘落在右列起点
            bgBlue.setTranslateX(playerBlueOffset(w));
            return;
        }
        double s = sidebarWidthFor(idx);
        if (s <= 1) return;
        bgBlue.setTranslateX(-(w - s));
    }

    /** 淡蓝层可见度：播放页与歌单/设置页有蓝，搜索页透明；再乘浅蓝背景不透明度 */
    private double blueTargetOpacity(int idx) {
        double vis = (idx == 0 || idx == 1 || idx == 3) ? 1.0 : 0.0;
        return vis * Math.max(0.0, Math.min(1.0, bgBlueOpacity / 100.0));
    }

    // ==================== 窗口尺寸响应：大窗口放大主要文字 ====================

    /**
     * 按窗口大小给主要文字一个温和的字号倍率：以 1280×800 为 1.0 基准，最大 1.28 倍。
     * 小窗口保持不变（不缩小），保证最小尺寸下内容仍然完整。
     */
    private void updateResponsiveFontScale() {
        if (root == null) return;
        double w = root.getWidth(), h = root.getHeight();
        if (w <= 1 || h <= 1) return;
        double s = Math.min(w / 1280.0, h / 800.0);
        s = Math.max(1.0, Math.min(1.28, s));
        if (Math.abs(s - uiFontScale) < 0.02) return;   // 变化太小就别折腾，避免反复重排
        uiFontScale = s;
        applyFontScaleToMainTexts();
    }

    /** 把当前倍率套到主要文字：播放页标题/歌手/时间、右侧歌单标题与行标题、顶部导航、两个侧栏 */
    private void applyFontScaleToMainTexts() {
        if (leftTitle != null) {
            // 只改字号不碰文字内容（英文粗斜体字形由 applyLeftTitleFont 负责替换，这里不动）
            leftTitle.setFont(Font.font(Font.getDefault().getFamily(), FontWeight.BOLD, 20 * uiFontScale));
        }
        if (leftArtist != null) {
            leftArtist.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:" + scaledPx(14) + "px;");
        }
        if (leftTime != null) {
            leftTime.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:" + scaledPx(11) + "px;");
        }
        if (playlistTitleLabel != null) {
            playlistTitleLabel.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:" + scaledPx(13)
                    + "px;-fx-font-weight:bold;");
        }
        if (listContainer != null) {
            for (Node n : listContainer.getChildren()) {
                if (n.getProperties().get("titleLabel") instanceof Label lbl) {
                    lbl.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:" + scaledPx(13) + "px;");
                }
            }
        }
        for (NavButton nb : navButtons) nb.refreshFontScale(uiFontScale);
        refreshNavLabelFonts();
    }

    /** 侧栏（设置/歌单）文字跟着倍率走；字重按当前选中项恢复 */
    private void refreshNavLabelFonts() {
        for (int i = 0; i < settingsNavCells.size(); i++) {
            if (settingsNavCells.get(i).getProperties().get("label") instanceof Label lb) {
                lb.setFont(Font.font(Font.getDefault().getFamily(),
                        i == currentSettingsTab ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
            }
        }
        for (int i = 0; i < favNavCells.size(); i++) {
            if (favNavCells.get(i).getProperties().get("label") instanceof Label lb) {
                lb.setFont(Font.font(Font.getDefault().getFamily(),
                        i == currentFavTab ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
            }
        }
    }

    /** 字号乘以当前倍率，保留一位小数（内联样式里写整数 px 更稳） */
    private String scaledPx(double base) {
        return String.valueOf(Math.round(base * uiFontScale * 10) / 10.0);
    }

    /** 应用浅蓝背景不透明度：按当前所在页的目标可见度即时刷新（拖动滑块时实时预览） */
    private void applyBgBlueOpacity() {
        if (bgBlue == null) return;
        // 仅在无页面切换动画进行时才直接改写，避免与蓝层平移动画抢属性
        if (centerSwitchTL == null || centerSwitchTL.getStatus() != javafx.animation.Animation.Status.RUNNING) {
            bgBlue.setOpacity(blueTargetOpacity(pendingNavIndex));
        }
    }

    /** 应用白色底不透明度：越低越透，桌面从白色底透出（与浅蓝层叠加） */
    private void applyWhiteBgOpacity() {
        if (centerWhiteBg == null) return;
        centerWhiteBg.setOpacity(Math.max(0.0, Math.min(1.0, whiteBgOpacity / 100.0)));
        refreshRootGlass();   // 同步刷新卡片白底（查找变量 -card-bg）的不透明度
    }

    /** 刷新根节点上的「卡片白底」查找变量：白 + alpha 跟随白色底不透明度。
     *  歌单列表容器 / 设置卡片 / 视频行都引用 -card-bg，滑块一动即整体联动变半透明（磨砂玻璃）。 */
    private void refreshRootGlass() {
        if (root == null) return;
        double a = Math.max(0.5, Math.min(1.0, whiteBgOpacity / 100.0));
        // 卡片底色跟面板色走：暗色主题下若是写死白色，卡片会是白底配浅色字，整页看不清
        root.setStyle("-fx-background-color:transparent;-fx-background-radius:" + windowCornerRadius
                + ";-card-bg:" + rgba(theme("panel"), a) + ";");
    }

    /** 惰性取分离服务：首次真正用到时才加载 ONNX Runtime，避免缺依赖时连主界面都起不来 */
    private VocalSeparationService separationService() {
        if (separationService == null) {
            synchronized (this) {
                if (separationService == null) separationService = new VocalSeparationService();
            }
        }
        return separationService;
    }

    /** backgrounds 文件夹里的所有图片（按文件名排序），目录不存在返回 null */
    private static File[] backgroundImageFiles() {
        File[] files = new File(BG_DIR).listFiles(f -> f.isFile() && isBackgroundImage(f.getName()));
        if (files != null) {
            Arrays.sort(files, Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        }
        return files;
    }

    /** 取 backgrounds 文件夹里的第一张图，没有则返回 null */
    private static String firstBackgroundImage() {
        File[] files = backgroundImageFiles();
        return files == null || files.length == 0 ? null : files[0].getAbsolutePath();
    }

    /** 随机取 backgrounds 文件夹里的一张图，没有则返回 null */
    private static String randomBackgroundImage() {
        File[] files = backgroundImageFiles();
        return files == null || files.length == 0 ? null : files[new Random().nextInt(files.length)].getAbsolutePath();
    }

    /** 从 backgrounds 文件夹应用背景：random=true 随机挑一张（启动/换一张），否则用第一张 */
    private void applyBackgroundFromDisk(boolean random) {
        backgroundImagePath = random ? randomBackgroundImage() : firstBackgroundImage();
        bgSourceImage = null;
        applyCustomBackgroundImage();
    }

    /** 是否是允许用作背景的图片文件 */
    private static boolean isBackgroundImage(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
                || n.endsWith(".bmp") || n.endsWith(".gif") || n.endsWith(".webp");
    }

    /** 应用自定义背景图片（PCL 风格）：铺满内容区，等比裁切（cover），可调不透明度 */
    private void applyCustomBackgroundImage() {
        if (bgImageLayer == null || bgImageCanvas == null) return;
        // 强制启用：没设置或原图已被删时，自动用 backgrounds 文件夹里的第一张
        if (backgroundImagePath == null || !new File(backgroundImagePath).isFile()) {
            backgroundImagePath = firstBackgroundImage();
        }
        if (backgroundImagePath == null) {
            bgImageLayer.setVisible(false);
            bgImageCanvas.setWidth(0);
            bgImageCanvas.setHeight(0);
            bgSourceImage = null;
            return;
        }
        try {
            // 只解码一次：拖动不透明度/模糊滑块时复用，避免反复读盘
            if (bgSourceImage == null) {
                bgSourceImage = new Image(new File(backgroundImagePath).toURI().toString(),
                        1920, 1080, true, true, false);
                if (bgSourceImage.isError()) {
                    bgSourceImage = null;
                    throw new Exception("图片读取失败");
                }
            }
            bgImageLayer.setOpacity(Math.max(0.0, Math.min(1.0, bgImageOpacity / 100.0)));
            bgImageLayer.setVisible(true);
            drawBackgroundImage();
        } catch (Exception e) {
            System.err.println("[bg] 背景图加载失败：" + e.getMessage());
            bgImageLayer.setVisible(false);
        }
    }

    /** 按 cover 规则把图片画到画布：等比铺满、居中裁切，任何宽高比都不变形；
     *  模糊开启时画布四周留出余量，并用边缘像素拉伸填满，这样模糊采样不会碰到透明区，也就不会出现白边 */
    private void drawBackgroundImage() {
        if (bgImageCanvas == null || bgSourceImage == null || bgImageLayer == null) return;
        double w = bgImageLayer.getWidth();
        double h = bgImageLayer.getHeight();
        if (w < 1 || h < 1) return;
        double imgW = bgSourceImage.getWidth();
        double imgH = bgSourceImage.getHeight();
        if (imgW < 1 || imgH < 1) return;
        // 模糊余量：四周多画 blur*3，模糊后仍有内容可采样
        double bleed = bgImageBlur > 0 ? bgImageBlur * 3.0 : 0;
        double cw = w + bleed * 2;
        double ch = h + bleed * 2;
        bgImageCanvas.setWidth(cw);
        bgImageCanvas.setHeight(ch);
        bgImageCanvas.setLayoutX(-bleed);
        bgImageCanvas.setLayoutY(-bleed);
        bgImageCanvas.setEffect(bgImageBlur > 0 ? new GaussianBlur(bgImageBlur) : null);
        GraphicsContext g = bgImageCanvas.getGraphicsContext2D();
        g.clearRect(0, 0, cw, ch);
        // cover：缩放只按可视区计算，图片本身不会被放大
        double scale = Math.max(w / imgW, h / imgH);
        double dw = imgW * scale;
        double dh = imgH * scale;
        double dx = (cw - dw) / 2;
        double dy = (ch - dh) / 2;
        if (bleed > 0) {
            // 左右用最左/最右一列像素拉伸，上下用最上/最下一行拉伸（四角也一起补上）
            g.drawImage(bgSourceImage, 0, 0, 1, imgH, 0, dy, dx, dh);
            g.drawImage(bgSourceImage, imgW - 1, 0, 1, imgH, dx + dw, dy, cw - dx - dw, dh);
            g.drawImage(bgSourceImage, 0, 0, imgW, 1, 0, 0, cw, dy);
            g.drawImage(bgSourceImage, 0, imgH - 1, imgW, 1, 0, dy + dh, cw, ch - dy - dh);
        }
        g.drawImage(bgSourceImage, dx, dy, dw, dh);
    }

    /** 应用浅蓝背景：整片均匀淡蓝（不再做左透明→右淡蓝的渐变过渡）+ 高斯模糊；模糊强度由独立的「浅蓝背景模糊」滑块控制 */
    private void applyBgBlueFrost() {
        if (bgBlue == null) return;
        BackgroundFill fill = new BackgroundFill(Color.web(theme("rightBg")), CornerRadii.EMPTY, Insets.EMPTY);
        // 高斯模糊让淡蓝与左缘过渡更柔（磨砂感由模糊提供）；强度由「浅蓝背景模糊」滑块独立控制
        bgBlue.setBackground(new Background(fill));
        double r = Math.max(0.0, Math.min(16.0, bgBlueBlur / 30.0 * 16));
        bgBlue.setEffect(r <= 0.05 ? null : new GaussianBlur(r));
    }

    // ===== 播放页局部毛玻璃：整窗 ACCENT_ENABLE_BLURBEHIND 模糊桌面，再用反向裁剪只让左右卡片透出模糊 =====
    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private interface User32Accent extends com.sun.jna.Library {
        User32Accent INSTANCE = com.sun.jna.Native.load("user32", User32Accent.class);
        boolean SetWindowCompositionAttribute(WinDef.HWND hwnd, WINCOMPATTRDATA pAttrData);
    }

    /** 屏幕捕获排除：WDA_EXCLUDEFROMCAPTURE=0x11 让本窗口不参与屏幕捕获，
     *  这样采样窗口背后的桌面时不会把自己拍进去（毛玻璃模糊的前提）。 */
    private interface User32Affinity extends com.sun.jna.Library {
        User32Affinity INSTANCE = com.sun.jna.Native.load("user32", User32Affinity.class);
        boolean SetWindowDisplayAffinity(WinDef.HWND hwnd, int dwAffinity);
    }

    public static class ACCENTPOLICY extends com.sun.jna.Structure {
        public int nAccentState;
        public int nFlags;
        public int nColor;
        public int nAnimationId;
        public ACCENTPOLICY() { super(); }
        @Override protected java.util.List<String> getFieldOrder() {
            return java.util.Arrays.asList("nAccentState", "nFlags", "nColor", "nAnimationId");
        }
    }

    public static class WINCOMPATTRDATA extends com.sun.jna.Structure {
        public int nAttribute;
        public com.sun.jna.Pointer pData;
        public int ulDataSize;
        public WINCOMPATTRDATA() { super(); }
        @Override protected java.util.List<String> getFieldOrder() {
            return java.util.Arrays.asList("nAttribute", "pData", "ulDataSize");
        }
    }

    private WinDef.HWND getMainWindowHwnd() {
        if (!isWindows() || primaryStage == null) return null;
        if (mainHwnd != null) return mainHwnd;
        try {
            Object peer = null;
            for (String m : new String[]{"impl_getPeer", "getPeer"}) {
                try { java.lang.reflect.Method mm = primaryStage.getClass().getMethod(m); peer = mm.invoke(primaryStage); if (peer != null) break; }
                catch (Throwable ignore) {}
            }
            if (peer != null) {
                try {
                    long hwnd = (long) peer.getClass().getMethod("getNativeWindow").invoke(peer);
                    mainHwnd = new WinDef.HWND(new com.sun.jna.Pointer(hwnd));
                    return mainHwnd;
                } catch (Throwable ignore) {}
            }
        } catch (Throwable ignore) {}
        return null;
    }

    /** 整窗 ACCENT_ENABLE_BLURBEHIND：把窗口透明处的桌面做成毛玻璃（局部靠反向裁剪实现） */
    private void setWindowBlurBehind(boolean enable) {
        WinDef.HWND hwnd = getMainWindowHwnd();
        if (hwnd == null) return;
        try {


            ACCENTPOLICY ap = new ACCENTPOLICY();
            ap.nAccentState = enable ? 3 : 0;   // 3=ACCENT_ENABLE_BLURBEHIND, 0=ACCENT_DISABLED
            ap.nFlags = 0;
            ap.nColor = 0;
            ap.nAnimationId = 0;
            ap.write();
            WINCOMPATTRDATA wcad = new WINCOMPATTRDATA();
            wcad.nAttribute = 19;                // WCA_ACCENT_POLICY
            wcad.pData = ap.getPointer();
            wcad.ulDataSize = ap.size();
            wcad.write();
            User32Accent.INSTANCE.SetWindowCompositionAttribute(hwnd, wcad);
        } catch (Throwable ignore) {}
    }

    /** 整窗模糊调度：播放页开「局部毛玻璃」时整窗模糊 + 白底/蓝底半透明磨砂；
     *  非播放页只要白色底或左侧淡蓝未全不透明，也开启整窗模糊，让透明处透出被模糊的桌面（毛玻璃）。 */
    private void updateCardBlur() {
        if (!isWindows()) return;
        boolean onPlayer = cardBlurEnabled && isOnPlayerPage() && leftPlayer != null && rightBorderPane != null;
        if (!onPlayer) {
            // 非播放页：白色底或左侧淡蓝未全不透明 → 开整窗模糊，透明处透出磨砂桌面；
            // 否则关模糊、恢复实心白/蓝底
            boolean transparentBg = (whiteBgOpacity < 100)
                    || ((bgBlueOpacity < 100) && blueTargetOpacity(pendingNavIndex) > 0);
            setWindowBlurBehind(transparentBg);
            if (centerWhiteBg != null) { centerWhiteBg.setClip(null); applyWhiteBgOpacity(); }
            if (bgBlue != null) { bgBlue.setClip(null); bgBlue.setOpacity(blueTargetOpacity(pendingNavIndex)); }
            return;
        }
        // 播放页：整窗模糊（窗口透明处透出模糊桌面）+ 把白底/蓝底改为半透明磨砂底色，
        // 既保留白/蓝底色、又让模糊桌面透出（磨砂玻璃质感）
        setWindowBlurBehind(true);
        if (centerWhiteBg != null) {
            centerWhiteBg.setClip(null);
            applyWhiteBgOpacity();   // 与歌单/设置页同一档位、同一不透明度，保持一致
        }
        if (bgBlue != null) {
            bgBlue.setClip(null);
            bgBlue.setOpacity(blueTargetOpacity(pendingNavIndex));
        }
    }

    private void switchPage(Node newPage) {
        if (currentCenterPage != null && pageOf(currentCenterPage) == newPage) return;
        // 离开了主播放页（GridPane）时，自动关闭歌词设置
        if (!(newPage instanceof GridPane)) {
            closeLyricSettings();
        }

        // 播放页（GridPane）不挂平滑滚动：它不显示滚动条，且内层列表要自己接管滚轮
        ScrollPane newWrapped = wrapInScroll(newPage, !(newPage instanceof GridPane));
        double w = centerStack.getWidth() > 1 ? centerStack.getWidth() : 640;

        // 初次（理论上不会走到，init 已放好播放页）：直接落入并淡入
        if (currentCenterPage == null) {
            centerStack.getChildren().add(newWrapped);
            currentCenterPage = newWrapped;
            bgBlue.setTranslateX(blueTargetX(pendingNavIndex, w));
            bgBlue.setOpacity(blueTargetOpacity(pendingNavIndex));
            fadeInPage(newWrapped);
            return;
        }

        ScrollPane oldWrapped = (ScrollPane) currentCenterPage;
        centerStack.getChildren().add(newWrapped);
        currentCenterPage = newWrapped;

        // 淡蓝层：从当前位置非线性（弹性）平移到目标落点；页面内容独立淡入淡出，不随蓝一起横移
        double fromX = bgBlue.getTranslateX(), fromO = bgBlue.getOpacity();
        double toX = blueTargetX(pendingNavIndex, w), toO = blueTargetOpacity(pendingNavIndex);

        if (centerSwitchTL != null && centerSwitchTL.getStatus() == javafx.animation.Animation.Status.RUNNING) {
            centerSwitchTL.stop();
            if (csOldWrapped != null) centerStack.getChildren().remove(csOldWrapped);
        }
        csOldWrapped = oldWrapped;

        // 各条动画错开收尾：旧页先快速退场 → 新页淡入 → 新页上浮落定 → 蓝层最后用弹性滑到位，
        // 不再所有属性都在同一帧结束，切换过程更有层次和余韵
        Timeline tl = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(oldWrapped.opacityProperty(), 1.0, Interpolator.EASE_BOTH),
                        new KeyValue(newWrapped.opacityProperty(), 0.0, Interpolator.EASE_BOTH),
                        new KeyValue(newWrapped.translateYProperty(), 18, Interpolator.EASE_BOTH),
                        new KeyValue(bgBlue.translateXProperty(), fromX, BLUE_SPRING),
                        new KeyValue(bgBlue.opacityProperty(), fromO, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(170),
                        new KeyValue(oldWrapped.opacityProperty(), 0.0, Interpolator.EASE_IN)),
                new KeyFrame(Duration.millis(290),
                        new KeyValue(newWrapped.opacityProperty(), 1.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(380),
                        new KeyValue(newWrapped.translateYProperty(), 0.0, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(560),
                        new KeyValue(bgBlue.translateXProperty(), toX, BLUE_SPRING),
                        new KeyValue(bgBlue.opacityProperty(), toO, Interpolator.EASE_BOTH)));
        tl.setOnFinished(e -> {
            if (oldWrapped != null) centerStack.getChildren().remove(oldWrapped);
            newWrapped.setTranslateY(0);
            csOldWrapped = null;
            centerSwitchTL = null;
            // 布局稳定后再对齐一次：播放页蓝层要刚好从右列起点开始
            Platform.runLater(() -> {
                updateCardBlur();
                alignBgBlueToSidebar();
            });
        });
        centerSwitchTL = tl;
        tl.play();
    }

    /** 页面内容独立淡入（带轻微上浮），不随淡蓝层横移 */
    private void fadeInPage(Node wrapper) {
        wrapper.setOpacity(0);
        wrapper.setTranslateY(16);
        // 淡入和上浮分开收尾：上浮再慢一点，落定更柔和
        Timeline in = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(wrapper.opacityProperty(), 0, Interpolator.EASE_OUT),
                        new KeyValue(wrapper.translateYProperty(), 16, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(260),
                        new KeyValue(wrapper.opacityProperty(), 1.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(380),
                        new KeyValue(wrapper.translateYProperty(), 0, Interpolator.EASE_BOTH)));
        in.setOnFinished(e -> wrapper.setTranslateY(0));
        in.play();
    }

    // ==================== 启动动画（参考鸿蒙开机：光环聚拢 + 呼吸扩散）====================

    /** 构建启动遮罩：主题色渐变底 + 图标 + 旋转光环 + 外扩呼吸圈 + 名称/扫光线 */
    private Node buildStartupSplash() {
        StackPane splash = new StackPane();
        splash.setStyle("-fx-background-color: linear-gradient(to bottom, " + theme("panel") + ", "
                + themeOr("cardHover", "panel") + ");-fx-background-radius:" + windowCornerRadius + ";");

        // 图标大一点，和放大的文字成比例
        double iconSize = 96;
        ImageView iconView = new ImageView();
        try (java.io.InputStream is = getClass().getResourceAsStream("/app_icon.png")) {
            if (is != null) iconView.setImage(new Image(is));
        } catch (Exception ignored) { }
        iconView.setFitWidth(iconSize);
        iconView.setFitHeight(iconSize);
        iconView.setPreserveRatio(true);
        Rectangle iconClip = new Rectangle(iconSize, iconSize);
        iconClip.setArcWidth(22);
        iconClip.setArcHeight(22);
        iconView.setClip(iconClip);
        iconView.setEffect(new DropShadow(20, 0, 8, Color.web(C_PRIMARY, 0.26)));

        // 光环：浅色轨道 + 主题色缺口圆弧（一直旋转）
        double ringR = 74;
        Circle ringTrack = new Circle(ringR, Color.TRANSPARENT);
        ringTrack.setStroke(Color.web(C_PRIMARY, 0.12));
        ringTrack.setStrokeWidth(2.6);

        Circle ringArc = new Circle(ringR, Color.TRANSPARENT);
        ringArc.setStroke(Color.web(C_PRIMARY));
        ringArc.setStrokeWidth(2.6);
        ringArc.setStrokeLineCap(StrokeLineCap.ROUND);
        double circumference = 2 * Math.PI * ringR;
        ringArc.getStrokeDashArray().setAll(circumference * 0.22, circumference * 0.78);
        ringArc.setRotate(-90);

        // 呼吸圈：从图标处向外扩散，模拟开机"光晕"
        Circle pulse = new Circle(ringR, Color.TRANSPARENT);
        pulse.setStroke(Color.web(C_PRIMARY, 0.35));
        pulse.setStrokeWidth(2);
        pulse.setOpacity(0);

        StackPane iconStack = new StackPane(pulse, ringTrack, ringArc, iconView);
        iconStack.setMinSize(176, 176);
        iconStack.setPrefSize(176, 176);
        iconStack.setMaxSize(176, 176);

        // 应用名：逐字浮现（鸿蒙开机那种"文字一段段亮起来"的节奏），字号放大
        HBox nameBox = new HBox(0);
        nameBox.setAlignment(Pos.CENTER);
        List<Text> letters = new ArrayList<>();
        for (char ch : "plain bmusic player".toCharArray()) {
            Text letter = new Text(String.valueOf(ch));
            letter.setFont(Font.font(Font.getDefault().getFamily(), FontWeight.BOLD, 22));
            letter.setFill(themeColor("text"));
            letter.setOpacity(0);
            letters.add(letter);
            nameBox.getChildren().add(letter);
        }

        // 细扫光线：一条淡底 + 一段主题色高光来回扫
        Region line = new Region();
        line.setMinSize(170, 3);
        line.setPrefSize(170, 3);
        line.setMaxSize(170, 3);
        line.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.12) + ";-fx-background-radius:2;");

        Region sweep = new Region();
        sweep.setMinSize(70, 3);
        sweep.setPrefSize(70, 3);
        sweep.setMaxSize(70, 3);
        sweep.setStyle("-fx-background-color: linear-gradient(to right, " + rgba(C_PRIMARY, 0.0) + ", "
                + rgba(C_PRIMARY, 0.9) + ", " + rgba(C_PRIMARY, 0.0) + ");-fx-background-radius:2;");
        StackPane lineBox = new StackPane(line, sweep);
        lineBox.setMinSize(170, 3);
        lineBox.setPrefSize(170, 3);
        lineBox.setMaxSize(170, 3);
        Rectangle lineClip = new Rectangle(170, 3);
        lineClip.setArcWidth(4);
        lineClip.setArcHeight(4);
        lineBox.setClip(lineClip);
        StackPane.setAlignment(sweep, Pos.CENTER_LEFT);
        sweep.setTranslateX(-85);

        VBox box = new VBox(18, iconStack, nameBox, lineBox);
        box.setAlignment(Pos.CENTER);
        splash.getChildren().add(box);

        // 循环动画统一收进列表：收尾时一起停掉，避免动画一直持有已移除的节点
        List<Animation> anims = new ArrayList<>();

        RotateTransition spin = new RotateTransition(Duration.millis(1500), ringArc);
        spin.setByAngle(360);
        spin.setInterpolator(Interpolator.LINEAR);
        spin.setCycleCount(Animation.INDEFINITE);
        spin.play();
        anims.add(spin);

        Timeline pulseTl = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(pulse.scaleXProperty(), 1.0),
                        new KeyValue(pulse.scaleYProperty(), 1.0),
                        new KeyValue(pulse.opacityProperty(), 0.30)),
                new KeyFrame(Duration.millis(1000),
                        new KeyValue(pulse.scaleXProperty(), 1.42, Interpolator.EASE_OUT),
                        new KeyValue(pulse.scaleYProperty(), 1.42, Interpolator.EASE_OUT),
                        new KeyValue(pulse.opacityProperty(), 0.0, Interpolator.EASE_OUT)));
        pulseTl.setCycleCount(Animation.INDEFINITE);
        pulseTl.play();
        anims.add(pulseTl);

        Timeline sweepTl = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(sweep.translateXProperty(), -85.0)),
                new KeyFrame(Duration.millis(1100), new KeyValue(sweep.translateXProperty(), 85.0, Interpolator.EASE_BOTH)));
        sweepTl.setCycleCount(Animation.INDEFINITE);
        sweepTl.play();
        anims.add(sweepTl);

        // 入场：图标先淡入并缓缓撑开（更长），文字随后逐字"缩放浮现"
        iconStack.setOpacity(0);
        iconStack.setScaleX(0.86);
        iconStack.setScaleY(0.86);
        Timeline intro = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(iconStack.opacityProperty(), 0),
                        new KeyValue(iconStack.scaleXProperty(), 0.86),
                        new KeyValue(iconStack.scaleYProperty(), 0.86)),
                new KeyFrame(Duration.millis(700),
                        new KeyValue(iconStack.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(iconStack.scaleXProperty(), 1.0, Interpolator.EASE_BOTH),
                        new KeyValue(iconStack.scaleYProperty(), 1.0, Interpolator.EASE_BOTH)));
        intro.play();
        anims.add(intro);

        // 文字逐个出现：每个字从 1.35 倍缩回正常大小并淡入（模拟鸿蒙开机的字体载入缩放），
        // 错开 32ms、单个 620ms，整体拖到约 1.9 秒，节奏更有"呼吸感"
        for (int i = 0; i < letters.size(); i++) {
            Text letter = letters.get(i);
            letter.setScaleX(1.35);
            letter.setScaleY(1.35);
            Timeline letterTl = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(letter.opacityProperty(), 0),
                            new KeyValue(letter.scaleXProperty(), 1.35),
                            new KeyValue(letter.scaleYProperty(), 1.35)),
                    new KeyFrame(Duration.millis(380),
                            new KeyValue(letter.opacityProperty(), 1.0, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(620),
                            new KeyValue(letter.scaleXProperty(), 1.0, Interpolator.EASE_OUT),
                            new KeyValue(letter.scaleYProperty(), 1.0, Interpolator.EASE_OUT)));
            letterTl.setDelay(Duration.millis(620 + i * 32.0));
            letterTl.play();
            anims.add(letterTl);
        }

        splash.getProperties().put("splashAnims", anims);
        return splash;
    }

    /** 启动动画收尾：展示约 1.9 秒后淡出并移除；动画先于网络/歌单加载结束，不挡内容出现的节奏 */
    private void playStartupSplash(Node splash) {
        if (splash == null) return;
        PauseTransition hold = new PauseTransition(Duration.millis(1900));
        hold.setOnFinished(e -> {
            FadeTransition out = new FadeTransition(Duration.millis(300), splash);
            out.setToValue(0);
            out.setOnFinished(ev -> {
                if (splash.getParent() instanceof Pane p) p.getChildren().remove(splash);
                Object anims = splash.getProperties().get("splashAnims");
                if (anims instanceof List<?> list) {
                    for (Object a : list) if (a instanceof Animation an) an.stop();
                }
            });
            out.play();
        });
        hold.play();
    }

    private GridPane createMainContent() {
        GridPane grid = new GridPane();
        grid.setPadding(new Insets(0));
        // 透明：固定白底由 centerWhiteBg 提供，右侧淡蓝由 bgBlue 层提供（可左右滑动）
        grid.setStyle("-fx-background-color:transparent;");
        ColumnConstraints cc1 = new ColumnConstraints();
        cc1.setPercentWidth(PLAYER_LEFT_COLUMN_RATIO * 100);
        ColumnConstraints cc2 = new ColumnConstraints();
        cc2.setPercentWidth((1 - PLAYER_LEFT_COLUMN_RATIO) * 100);
        grid.getColumnConstraints().addAll(cc1, cc2);
        RowConstraints row = new RowConstraints();
        row.setVgrow(Priority.ALWAYS);
        grid.getRowConstraints().add(row);
        grid.add(createLeftPlayer(), 0, 0);
        grid.add(createRightPlaylist(), 1, 0);

        // 封面尺寸绑定到 grid 的列宽（由窗口决定，与封面自身无关，避免自引用闭环）。
        // 严格保持 4:3；同时受可用高度约束，窗口变矮时不会顶破下方控件；限制在 150~340。
        if (leftCoverFrame != null) {
            DoubleBinding coverW = Bindings.createDoubleBinding(() -> {
                double wByWidth = grid.getWidth() * 0.36 - 32;          // 左列 36% - 左右 padding
                double wByHeight = (grid.getHeight() - 230) * 4.0 / 3.0; // 预留标题/控制区高度
                double w = Math.min(wByWidth, wByHeight);
                w = Math.max(150, Math.min(w, 340));
                return w;
            }, grid.widthProperty(), grid.heightProperty());
            leftCoverFrame.prefWidthProperty().bind(coverW);
            leftCoverFrame.prefHeightProperty().bind(coverW.multiply(3.0 / 4.0));
            leftCoverFrame.minWidthProperty().bind(coverW);
            leftCoverFrame.minHeightProperty().bind(coverW.multiply(3.0 / 4.0));
        }
        return grid;
    }

    private void syncLeftPlayerFromState() {
        String bvid = currentBvid;
        if (bvid == null) {
            applyLeftTitle(null, (String) SONGS[currentIndex][0]);
            currentFavVideo = null;
            leftArtist.setText((String)SONGS[currentIndex][1]);
            leftTime.setText("0:00 / " + SONGS[currentIndex][2]);
            progressSlider.setMax(1);
            progressSlider.setValue((double)SONGS[currentIndex][3]);
            setPlayIcon(false);
            return;
        }

        List<FavVideo> curList = getCurrentPlaylist();
        FavVideo cur = null;
        if (curList != null) {
            for (FavVideo v : curList) {
                if (bvid.equals(v.bvid)) { cur = v; break; }
            }
        }

        if (cur != null) {
            applyLeftTitle(bvid, cur.title);
            currentFavVideo = cur;
            leftArtist.setText(cur.upName);
            leftTime.setText("0:00 / " + cur.durationStr());
            if (!bvid.equals(leftCoverBvid)) {
                loadAndSetCover(bvid);
            }
        } else {
            applyLeftTitle(bvid, bvid);
            currentFavVideo = null;
            leftArtist.setText("B 站视频");
            leftTime.setText("--:-- / --:--");
            if (!bvid.equals(leftCoverBvid)) {
                loadAndSetCover(bvid);
            }
        }
        loadLyricForCurrent();   // 必须在 setText 之后

        progressSlider.setMax(1);
        progressSlider.setValue(0);
        lastKnownTotal = 0; // ★ 重置
        setPlayIcon(audioPlayer != null && audioPlayer.isPlaying());
    }

    private VBox createLeftPlayer() {
        VBox left = new VBox(8);
        leftPlayer = left;
        left.setPadding(new Insets(20, 16, 8, 16));
        // 透明：白色底由底层 centerWhiteBg 提供，淡蓝在右侧由 bgBlue 层提供；
        // 不画不透明白底，这样「白色底不透明度 / 浅蓝背景不透明度」设置才能在播放页生效
        left.setStyle("-fx-background-color:transparent;");
        left.setAlignment(Pos.TOP_CENTER);
        VBox.setVgrow(left, Priority.ALWAYS);

        leftTitle = new TextField("未播放");
        leftArtist = new Label("");
        leftTime = new Label("0:00 / --:--");
        progressSlider = new Slider(0, 1, 0);
        leftPlayBtn = new Button("▶");

        syncLeftPlayerFromState();

        leftTitle.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:20px;-fx-font-weight:bold;"
                + "-fx-background-color:transparent;-fx-border-color:transparent;-fx-background-insets:0;"
                + "-fx-padding:2 6;-fx-alignment:CENTER;-fx-focus-color:transparent;"
                + "-fx-faint-focus-color:transparent;-fx-max-width:360;");
        leftArtist.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:14px;");
        VBox info = new VBox(2);
        info.setAlignment(Pos.CENTER);
        info.getChildren().addAll(leftTitle, leftArtist);
        leftInfo = info;
        // 切歌时标题/歌手淡入滑入（纯变换，不动布局）
        leftTitle.textProperty().addListener((obs, o, n) -> animateLeftMetaIn());
        // 歌名可直接点击编辑：失焦/回车保存，Esc 取消；保存后歌词按新名称搜索
        leftTitle.setEditable(currentTitleKey != null);
        leftTitle.focusedProperty().addListener((o, ov, nv) -> {
            if (nv) {
                // 进入编辑：英文歌名先还原为逻辑文字，便于正常输入
                if (isEnglishTitle(currentResolvedTitle) && !currentResolvedTitle.equals(leftTitle.getText()))
                    leftTitle.setText(currentResolvedTitle);
            } else {
                commitTitleEdit();
                applyLeftTitleFont();   // 失焦后统一恢复（数学粗斜体 / 系统默认）显示
            }
        });
        leftTitle.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ESCAPE) cancelTitleEdit();
        });
        leftTitle.setOnAction(e -> {
            commitTitleEdit();
            // 回车确认后让标题失焦，便于恢复数学粗斜体显示
            if (leftTitle.getScene() != null) leftTitle.getScene().getRoot().requestFocus();
        });

        leftCover = new ImageView();
        leftCover.setPreserveRatio(false);
        leftCover.setSmooth(true);
        // 缩小封面时开启高质量缓存，避免缩成小图出现锯齿/发虚（抗锯齿）
        leftCover.setCache(true);
        leftCover.setCacheHint(CacheHint.QUALITY);
        leftCover.imageProperty().bind(leftCoverImg);
        leftCover.setOpacity(0);

        // 歌词视图放在播放页右侧大区域（与播放列表二选一），不再叠在封面上。
        // 创建实例供右侧面板使用；这里不属于任何父节点。
        lyricView = new LyricView();
        lyricView.setMouseTransparent(true);
        // 歌词加载完成后，若启用了 3D 桌面歌词，则同步到 LyricRendererFX 悬浮窗
        lyricView.setOnLoadResult(ok -> syncLyricRenderer());

        leftCoverFrame = new StackPane(leftCover);
        leftCoverFrame.setAlignment(Pos.CENTER);
        // 默认尺寸，真正随窗口缩放的绑定在 createMainContent 里基于 grid 列宽设置
        // （不能绑到 left 自身宽度，否则会与封面 prefWidth 形成自引用闭环，导致缩小时不变）
        leftCoverFrame.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        leftCoverFrame.setPrefSize(COVER_W, COVER_H);
        leftCoverFrame.setMinSize(COVER_W, COVER_H);
        // 封面图填满 frame（preserveRatio=false 保证与 4:3 边框完全对齐、随窗口只缩放不拉伸错位），
        // 裁剪圆角随 frame 尺寸缩放，与边框圆角一致
        leftCover.setPreserveRatio(false);
        leftCover.fitWidthProperty().bind(leftCoverFrame.widthProperty());
        leftCover.fitHeightProperty().bind(leftCoverFrame.heightProperty());
        leftCoverClip = new Rectangle(COVER_W, COVER_H);
        leftCoverClip.widthProperty().bind(leftCoverFrame.widthProperty());
        leftCoverClip.heightProperty().bind(leftCoverFrame.heightProperty());
        leftCoverClip.setArcWidth(coverCornerRadius * 2);
        leftCoverClip.setArcHeight(coverCornerRadius * 2);
        leftCover.setClip(leftCoverClip);
        leftCoverFrame.setStyle(
                "-fx-background-color:" + theme("coverBg") + ";" +
                        "-fx-border-color:" + theme("coverBorder") + ";" +
                        "-fx-border-width:1.5;" +
                        "-fx-border-radius:" + coverCornerRadius + "px;" +
                        "-fx-background-radius:" + COVER_RADIUS + "px;");

        // 封面灵动交互：悬停轻轻放大 + 投影浮起；点击打开 B 站原视频页
        coverShadow = new DropShadow(0, 0, 0, Color.rgb(25, 118, 210, 0.32));
        leftCoverFrame.setEffect(coverShadow);
        leftCoverFrame.setCursor(Cursor.HAND);
        leftCoverFrame.setOnMouseEntered(e -> {
            if (coverBreathTl != null) coverBreathTl.pause();
            animateScale(leftCoverFrame, 1.035, 260);   // 悬停慢慢鼓起，幅度比呼吸大一点
            setCoverShadow(true);
        });
        leftCoverFrame.setOnMouseExited(e -> {
            setCoverShadow(false);
            animateScale(leftCoverFrame, 1.0, 240);
            // 等放大回落再继续呼吸，两段动画不抢 scale
            PauseTransition wait = new PauseTransition(Duration.millis(240));
            wait.setOnFinished(ev -> {
                if (coverBreathing && !leftCoverFrame.isHover()) startCoverBreath();
            });
            wait.play();
        });
        leftCoverFrame.setOnMouseClicked(e -> {
            if (leftCoverBvid != null && !leftCoverBvid.isEmpty()) {
                try { getHostServices().showDocument("https://www.bilibili.com/video/" + leftCoverBvid); }
                catch (Exception ignored) {}
            }
        });

        leftCoverImg.addListener((obs, o, img) -> {
            if (img != null) {
                leftCover.setOpacity(0);
                Timeline fade = new Timeline(
                        new KeyFrame(Duration.ZERO, new KeyValue(leftCover.opacityProperty(), 0, Interpolator.EASE_OUT)),
                        new KeyFrame(Duration.millis(260), new KeyValue(leftCover.opacityProperty(), 1.0, Interpolator.EASE_OUT))
                );
                fade.play();
            } else {
                leftCover.setOpacity(0);
            }
        });

        HBox controls = new HBox(16);
        controls.setAlignment(Pos.CENTER);
        Button prevBtn = new Button("<");
        Button nextBtn = new Button(">");
        styleCircleBtn(prevBtn, false, 44);
        styleCircleBtn(nextBtn, false, 44);
        styleCircleBtn(leftPlayBtn, true, 48);
        leftPlayBtn.setOnAction(e -> togglePlay());
        prevBtn.setOnAction(e -> prevSong());
        nextBtn.setOnAction(e -> nextSong());
        controls.getChildren().addAll(prevBtn, leftPlayBtn, nextBtn);
        attachBtnHover(prevBtn);
        attachBtnHover(nextBtn);
        attachBtnHover(leftPlayBtn);

        // ★★★ 新布局：时间显示 + 进度条（垂直居中） ★★★
        leftTime.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        HBox timeBox = new HBox(leftTime);
        timeBox.setAlignment(Pos.CENTER);
        timeBox.setPadding(new Insets(0));

        progressSlider.setValue(0);
        progressSlider.setMax(1);
        progressSlider.setShowTickLabels(false);
        progressSlider.setShowTickMarks(false);
        progressSlider.setSnapToTicks(false);
        progressSlider.getStyleClass().add("progress-slider");
        progressSlider.setCursor(Cursor.HAND);
        progressSlider.setPrefHeight(24);
        progressSlider.setMinHeight(24);
        progressSlider.setMaxHeight(24);

        // ★ 拖动开始时锁定 seeking，阻止 onProgress 回写
        progressSlider.setOnMousePressed(e -> seeking = true);
        progressSlider.setOnMouseReleased(e -> {
            seeking = false;
            seekFromSlider();
        });
        // ★ 键盘跳转
        progressSlider.setOnKeyPressed(e -> seeking = true);
        progressSlider.setOnKeyReleased(e -> {
            seeking = false;
            seekFromSlider();
        });
        // ★ 拖动过程中实时更新时间标签，并让歌词（主窗口 + 3D 桌面）跟随拖动位置
        progressSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            if (seeking && lastKnownTotal > 0) {
                double v = newVal.doubleValue();
                leftTime.setText(formatTime(v) + " / " + formatTime(lastKnownTotal));
                // 拖动时把当前拖动位置推给歌词，避免歌词停在实际播放位置、松手后被播放时间覆盖
                if (lyricView != null) lyricView.updateMillis(v);
                if (useLyricRendererFX && LyricRendererFX.isShowing()) LyricRendererFX.setProgress(v / 1000.0);
            }
        });

        // ★ 进度条已播放部分淡蓝色填充
        setupSliderTrackFill(progressSlider);

        // ★ 垂直排列：时间在上，进度条在下
        VBox bottomArea = new VBox(2);
        bottomArea.setAlignment(Pos.CENTER);
        bottomArea.setPadding(new Insets(0, 4, 0, 4));
        bottomArea.getChildren().addAll(timeBox, progressSlider);

        // ★ 标题与封面之间的固定间隔
        Region titleGap = new Region();
        titleGap.setPrefHeight(4);

        // ★ 左上角点赞 / 右上角收藏（与 B 站账号同步）
        likeBtn = createActionButton(ICON_THUMB_UP, "0");
        favBtn = createActionButton(ICON_STAR, "0");
        likeBtn.setOnAction(e -> toggleLikeCurrent());
        favBtn.setOnAction(e -> onFavButtonClicked());

        left.getChildren().addAll(info, titleGap, leftCoverFrame, controls, bottomArea);

        // 按钮脱离文档流覆盖在左上/右上，与标题同一行；最后添加，保证渲染在最上层
        StackPane overlay = new StackPane(likeBtn, favBtn);
        overlay.setPickOnBounds(false);
        StackPane.setAlignment(likeBtn, Pos.TOP_LEFT);
        StackPane.setAlignment(favBtn, Pos.TOP_RIGHT);
        StackPane.setMargin(likeBtn, new Insets(16, 0, 0, 10));
        StackPane.setMargin(favBtn, new Insets(16, 10, 0, 0));

        StackPane leftStack = new StackPane(left);
        leftStack.getChildren().add(overlay);
        VBox wrapper = new VBox(leftStack);
        VBox.setVgrow(leftStack, Priority.ALWAYS);
        leftPlayer = wrapper;

        if (leftCoverImg.get() != null) {
            leftCover.setOpacity(0);
            Timeline fade = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(leftCover.opacityProperty(), 0, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(260), new KeyValue(leftCover.opacityProperty(), 1.0, Interpolator.EASE_OUT))
            );
            fade.play();
        }
        return wrapper;
    }

    // ==================== 点赞 / 收藏（与 B 站同步） ====================

    /** B 站风格：图标在上、数量在下，默认灰色，激活后变色 */
    private Button createActionButton(String iconPath, String text) {
        javafx.scene.shape.SVGPath icon = new javafx.scene.shape.SVGPath();
        icon.setContent(iconPath);
        icon.setFill(Color.web("#9499A0"));
        icon.setScaleX(0.78);
        icon.setScaleY(0.78);

        Label num = new Label(text);
        num.setStyle("-fx-text-fill:#9499A0;-fx-font-size:10px;");

        VBox graphic = new VBox(-3, icon, num);
        graphic.setAlignment(Pos.CENTER);

        Button b = new Button();
        b.setGraphic(graphic);
        b.getProperties().put("count", num);
        b.setStyle(actionBtnStyle(false));
        b.setCursor(Cursor.HAND);
        b.setFocusTraversable(false);
        b.setPadding(new Insets(2, 4, 2, 4));
        attachTapFeedback(b);
        return b;
    }

    /** 取出按钮 graphic 里的图标节点 */
    private static javafx.scene.shape.SVGPath graphicIcon(Button b) {
        if (b != null && b.getGraphic() instanceof VBox g && !g.getChildren().isEmpty()
                && g.getChildren().get(0) instanceof javafx.scene.shape.SVGPath sp) {
            return sp;
        }
        return null;
    }

    private String actionBtnStyle(boolean active) {
        return "-fx-background-color:transparent;"
                + "-fx-text-fill:" + (active ? "#61666D" : "#9499A0") + ";"
                + "-fx-font-size:12px;"
                + "-fx-padding:4 6;"
                + "-fx-background-radius:8;"
                + "-fx-cursor:hand;";
    }

    private void applyLikeVisual(boolean liked) {
        if (likeBtn == null) return;
        likeBtn.setStyle(actionBtnStyle(liked));
        javafx.scene.shape.SVGPath sp = graphicIcon(likeBtn);
        String color = liked ? "#00AEEC" : "#9499A0";
        if (sp != null) sp.setFill(Color.web(color));
        if (likeBtn.getProperties().get("count") instanceof Label num) {
            num.setText(compactCount(likeCount));
            num.setStyle("-fx-text-fill:" + color + ";-fx-font-size:10px;");
        }
    }

    private void applyFavVisual(boolean faved) {
        if (favBtn == null) return;
        favBtn.setStyle(actionBtnStyle(faved));
        javafx.scene.shape.SVGPath sp = graphicIcon(favBtn);
        String color = faved ? "#FFB027" : "#9499A0";
        if (sp != null) sp.setFill(Color.web(color));
        if (favBtn.getProperties().get("count") instanceof Label num) {
            num.setText(compactCount(favCount));
            num.setStyle("-fx-text-fill:" + color + ";-fx-font-size:10px;");
        }
    }

    /** 数字压缩：10000 → 1.0万 */
    private static String compactCount(int n) {
        if (n >= 10000) return String.format("%.1f万", n / 10000.0);
        return String.valueOf(n);
    }

    /** 切歌后刷新点赞/收藏状态与计数（由 applyLeftTitle 触发，同一首歌不重复请求） */
    private void refreshVideoActions(String bvid) {
        if (bvid == null || bvid.isEmpty() || bvid.equals(actionsBvid)) return;
        actionsBvid = bvid;
        likedCurrent = false;
        favedFolderIds = Collections.emptyList();
        currentAid = 0;
        likeCount = 0;
        favCount = 0;
        applyLikeVisual(false);
        applyFavVisual(false);
        if (bvid.startsWith("local:")) return;   // 本地歌曲没有点赞/收藏，别去请求 B 站接口
        if (biliCookie == null || biliCookie.isBlank()) return;
        new Thread(() -> {
            long aid = 0;
            int likes = 0, favs = 0;
            try {
                String json = biliGet("https://api.bilibili.com/x/web-interface/view?bvid=" + bvid);
                Matcher am = Pattern.compile("\"aid\"\\s*:\\s*(\\d+)").matcher(json);
                if (am.find()) aid = Long.parseLong(am.group(1));
                int si = json.indexOf("\"stat\":{");
                if (si >= 0) {
                    String stat = json.substring(si, Math.min(json.length(), si + 600));
                    Matcher lm = Pattern.compile("\"like\"\\s*:\\s*(\\d+)").matcher(stat);
                    Matcher fm = Pattern.compile("\"favorite\"\\s*:\\s*(\\d+)").matcher(stat);
                    if (lm.find()) likes = Integer.parseInt(lm.group(1));
                    if (fm.find()) favs = Integer.parseInt(fm.group(1));
                }
            } catch (Exception ignored) {}
            boolean liked = queryLiked(bvid);
            List<Long> faved = new ArrayList<>();
            long mid = fetchUserMid(biliCookie);
            if (aid > 0 && mid > 0) {
                for (FavFolderWithState f : fetchFavFoldersWithState(mid, aid)) {
                    if (f.faved) faved.add(f.id);
                }
            }
            final long aidF = aid;
            final int likesF = likes, favsF = favs;
            final boolean likedF = liked;
            final List<Long> favedF = faved;
            javafx.application.Platform.runLater(() -> {
                if (!bvid.equals(actionsBvid)) return;
                currentAid = aidF;
                likeCount = likesF;
                favCount = favsF;
                likedCurrent = likedF;
                favedFolderIds = new ArrayList<>(favedF);
                applyLikeVisual(likedF);
                applyFavVisual(!favedF.isEmpty());
            });
        }, "bili-actions-state").start();
    }

    private boolean queryLiked(String bvid) {
        Boolean r = queryLikedExact(bvid);
        return r != null && r;
    }

    /** 查询服务端点赞态：TRUE=已赞 / FALSE=未赞 / null=查询失败（网络、风控、未登录等） */
    private Boolean queryLikedExact(String bvid) {
        try {
            String json = biliGet("https://api.bilibili.com/x/web-interface/archive/has/like?bvid=" + bvid);
            if (extractJsonInt(json, "code") != 0) return null;
            return extractJsonInt(json, "data") == 1;
        } catch (Exception e) {
            return null;
        }
    }

    private void toggleLikeCurrent() {
        final String bvid = currentBvid;
        if (bvid == null || bvid.isEmpty()) return;
        if (biliCookie == null || biliCookie.isBlank()) {
            showSimpleAlert("请先在「设置 → 账号管理」登录 B 站");
            return;
        }
        String csrf = cookieValue(biliCookie, "bili_jct");
        if (csrf == null || csrf.isEmpty()) {
            showSimpleAlert("登录信息缺少 csrf，请退出后重新登录");
            return;
        }
        final String csrfToken = csrf;
        if (likeBtn != null) likeBtn.setDisable(true);
        new Thread(() -> {
            try {
                // 以服务端实际状态为准再取反；查询失败时退回本地态，避免永远只发「点赞」导致取消不掉
                Boolean serverLiked = queryLikedExact(bvid);
                boolean baseLiked = serverLiked != null ? serverLiked : likedCurrent;
                final boolean wantLike = !baseLiked;
                Map<String, String> form = new LinkedHashMap<>();
                form.put("bvid", bvid);
                // B 站点赞接口取值：1=点赞，2=取消点赞（传 0 会直接返回 -400 请求错误）
                form.put("like", wantLike ? "1" : "2");
                form.put("csrf", csrfToken);
                // 写接口必须带视频页 Referer，用站点根会被风控拦（-352）导致点赞/取消都失败
                String resp = biliPostForm("https://api.bilibili.com/x/web-interface/archive/like", form,
                        "https://www.bilibili.com/video/" + bvid);
                int code = extractJsonInt(resp, "code");
                String msg = extractJsonStr(resp, "message");
                System.out.println("[like] " + bvid + (wantLike ? " 点赞" : " 取消")
                        + " → code=" + code + " msg=" + msg);
                // 65006 = 重复操作：服务端状态已经和请求一致，也算成功
                if (code == 0 || code == 65006) {
                    // 稍等片刻后重查服务端，界面一律以 B 站真实状态为准
                    Thread.sleep(600);
                    Boolean now = queryLikedExact(bvid);
                    final boolean nowLiked = now != null ? now : wantLike;
                    javafx.application.Platform.runLater(() -> {
                        if (likeBtn != null) likeBtn.setDisable(false);
                        int delta = nowLiked == baseLiked ? 0 : (nowLiked ? 1 : -1);
                        likedCurrent = nowLiked;
                        likeCount = Math.max(0, likeCount + delta);
                        applyLikeVisual(nowLiked);
                    });
                } else {
                    javafx.application.Platform.runLater(() -> {
                        if (likeBtn != null) likeBtn.setDisable(false);
                        showSimpleAlert("点赞操作失败（code=" + code
                                + (msg != null && !msg.isEmpty() ? "：" + msg : "") + "）");
                    });
                }
            } catch (Exception ex) {
                javafx.application.Platform.runLater(() -> {
                    if (likeBtn != null) likeBtn.setDisable(false);
                    showSimpleAlert("网络错误：" + ex.getMessage());
                });
            }
        }, "bili-like").start();
    }

    /** 收藏按钮：已收藏 → 直接取消；未收藏 → 弹窗多选收藏夹 */
    private void onFavButtonClicked() {
        if (currentBvid == null || currentBvid.isEmpty()) return;
        if (biliCookie == null || biliCookie.isBlank()) {
            showSimpleAlert("请先在「设置 → 账号管理」登录 B 站");
            return;
        }
        if (currentAid <= 0) {
            showSimpleAlert("视频信息还没准备好，请稍后再试");
            return;
        }
        if (!favedFolderIds.isEmpty()) {
            removeFromAllFavFolders();
        } else {
            openFavFolderPicker();
        }
    }

    /** 打开多选收藏夹窗口（默认按当前收藏状态勾选） */
    private void openFavFolderPicker() {
        if (favFolderStage != null && favFolderStage.isShowing()) {
            favFolderStage.toFront();
            return;
        }
        if (favBtn != null) favBtn.setDisable(true);
        final long aid = currentAid;
        new Thread(() -> {
            long mid = fetchUserMid(biliCookie);
            List<FavFolderWithState> folders = mid <= 0
                    ? new ArrayList<>()
                    : fetchFavFoldersWithState(mid, aid);
            javafx.application.Platform.runLater(() -> {
                if (favBtn != null) favBtn.setDisable(false);
                showFavFolderPicker(folders, aid);
            });
        }, "bili-fav-pick").start();
    }

    private void showFavFolderPicker(List<FavFolderWithState> folders, long aid) {
        // 透明窗口：圆角外真正透出桌面，阴影不被裁切
        Stage st = new Stage(StageStyle.TRANSPARENT);
        favFolderStage = st;
        if (primaryStage != null) st.initOwner(primaryStage);

        // 标题栏
        Label title = new Label("收藏到");
        title.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:15px;-fx-font-weight:bold;");
        Region hSpacer = new Region();
        HBox.setHgrow(hSpacer, Priority.ALWAYS);
        Button closeBtn = new Button("×");
        closeBtn.setStyle("-fx-background-color:transparent;-fx-text-fill:" + C_SUB
                + ";-fx-font-size:17px;-fx-padding:0 2;-fx-cursor:hand;");
        closeBtn.setOnAction(e -> st.close());
        HBox header = new HBox(8, title, hSpacer, closeBtn);
        header.setAlignment(Pos.CENTER_LEFT);
        header.setPadding(new Insets(14, 12, 6, 16));

        // 收藏夹列表：设置页同款自定义复选框（圆环 + 蓝色圆点），可多选
        VBox rows = new VBox(2);
        List<Long> folderIds = new ArrayList<>();
        List<boolean[]> folderStates = new ArrayList<>();
        if (folders.isEmpty()) {
            Label empty = new Label("没有可用的收藏夹（可能未登录或网络异常）");
            empty.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
            empty.setPadding(new Insets(10, 6, 10, 6));
            rows.getChildren().add(empty);
        }
        for (FavFolderWithState f : folders) {
            final boolean[] sel = {f.faved};
            Node dot = createCustomCheckBox(f.faved, v -> sel[0] = v);

            Label name = new Label(f.title);
            name.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;");
            Label cnt = new Label(String.valueOf(f.count));
            cnt.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);

            HBox row = new HBox(10, dot, name, gap, cnt);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(9, 10, 9, 10));
            row.setStyle("-fx-background-color:transparent;-fx-background-radius:8;-fx-cursor:hand;");
            row.setOnMouseEntered(e -> row.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.06)
                    + ";-fx-background-radius:8;-fx-cursor:hand;"));
            row.setOnMouseExited(e -> row.setStyle("-fx-background-color:transparent;-fx-background-radius:8;-fx-cursor:hand;"));
            // 点整行也能切换（点圆点本身的事件已被内部 consume）
            row.setOnMouseClicked(e -> {
                Object t = dot.getProperties().get("toggle");
                if (t instanceof Runnable r) r.run();
            });

            folderIds.add(f.id);
            folderStates.add(sel);
            rows.getChildren().add(row);
        }
        ScrollPane sp = new ScrollPane(rows);
        sp.setFitToWidth(true);
        sp.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sp.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-padding:0 8;");
        StackPane spWrap = wrapWithEdgeFade(sp, C_PANEL);   // 收藏夹列表上下边缘渐隐
        VBox.setVgrow(spWrap, Priority.ALWAYS);

        // 底部
        Label tip = new Label("可多选");
        tip.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        Region fSpacer = new Region();
        HBox.setHgrow(fSpacer, Priority.ALWAYS);
        Button ok = new Button("确定");
        ok.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white;"
                + "-fx-font-size:13px;-fx-padding:6 24;-fx-background-radius:16;-fx-cursor:hand;");
        HBox footer = new HBox(10, tip, fSpacer, ok);
        footer.setAlignment(Pos.CENTER_LEFT);
        footer.setPadding(new Insets(8, 14, 14, 16));
        ok.setOnAction(e -> {
            List<Long> add = new ArrayList<>();
            List<Long> del = new ArrayList<>();
            for (int i = 0; i < folderIds.size(); i++) {
                long id = folderIds.get(i);
                boolean selected = folderStates.get(i)[0];
                boolean was = favedFolderIds.contains(id);
                if (selected && !was) add.add(id);
                if (!selected && was) del.add(id);
            }
            st.close();
            if (add.isEmpty() && del.isEmpty()) return;
            applyFavSelection(aid, add, del);
        });

        VBox card = new VBox(header, spWrap, footer);
        card.setStyle("-fx-background-color:" + C_PANEL + ";-fx-background-radius:14;"
                + "-fx-border-color:" + C_BORDER + ";-fx-border-width:1;-fx-border-radius:14;"
                + "-fx-effect:dropshadow(gaussian,rgba(31,41,55,0.28),24,0.10,0,6);");

        // 无系统标题栏，允许拖动卡片移动窗口
        final double[] drag = new double[2];
        card.setOnMousePressed(e -> {
            drag[0] = e.getScreenX();
            drag[1] = e.getScreenY();
        });
        card.setOnMouseDragged(e -> {
            st.setX(st.getX() + e.getScreenX() - drag[0]);
            st.setY(st.getY() + e.getScreenY() - drag[1]);
            drag[0] = e.getScreenX();
            drag[1] = e.getScreenY();
        });

        // 四周留白给投影；scene 透明，圆角外不会出现白底
        StackPane holder = new StackPane(card);
        holder.setPadding(new Insets(16));
        holder.setStyle("-fx-background-color:transparent;");
        Scene scene = new Scene(holder, 392, 492);
        scene.setFill(Color.TRANSPARENT);
        st.setScene(scene);

        // 点击主窗口任意位置自动关闭（窗口本身非模态，事件才能传到主窗口）
        if (primaryStage != null && primaryStage.getScene() != null) {
            Scene ownerScene = primaryStage.getScene();
            javafx.event.EventHandler<MouseEvent> outside =
                    e -> { if (st.isShowing()) st.close(); };
            ownerScene.addEventFilter(MouseEvent.MOUSE_PRESSED, outside);
            st.setOnHidden(e -> ownerScene.removeEventFilter(MouseEvent.MOUSE_PRESSED, outside));
        }
        st.show();
    }

    /** 提交收藏变更（add_media_ids / del_media_ids 均支持逗号分隔多个收藏夹） */
    private void applyFavSelection(long aid, List<Long> add, List<Long> del) {
        String csrf = cookieValue(biliCookie, "bili_jct");
        if (csrf == null || csrf.isEmpty()) {
            showSimpleAlert("登录信息缺少 csrf，请退出后重新登录");
            return;
        }
        final String csrfToken = csrf;
        new Thread(() -> {
            try {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("rid", String.valueOf(aid));
                form.put("type", "2");
                if (!add.isEmpty()) form.put("add_media_ids", joinIds(add));
                if (!del.isEmpty()) form.put("del_media_ids", joinIds(del));
                form.put("csrf", csrfToken);
                String resp = biliPostForm("https://api.bilibili.com/x/v3/fav/resource/deal", form);
                int code = extractJsonInt(resp, "code");
                javafx.application.Platform.runLater(() -> {
                    if (code == 0) {
                        // 成功静默：不弹提示，只刷新图标状态
                        refreshActionsForce();
                    } else {
                        showSimpleAlert("操作失败（code=" + code + "）");
                    }
                });
            } catch (Exception ex) {
                javafx.application.Platform.runLater(() -> showSimpleAlert("网络错误：" + ex.getMessage()));
            }
        }, "bili-fav-apply").start();
    }

    /** 取消当前视频在所有收藏夹中的收藏 */
    private void removeFromAllFavFolders() {
        List<Long> ids = new ArrayList<>(favedFolderIds);
        if (ids.isEmpty()) return;
        applyFavSelection(currentAid, new ArrayList<>(), ids);
    }

    /** 强制重新拉取当前曲目的点赞/收藏状态 */
    private void refreshActionsForce() {
        String bvid = currentBvid;
        if (bvid == null) return;
        actionsBvid = null;
        refreshVideoActions(bvid);
    }

    private static String joinIds(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) {
            if (sb.length() > 0) sb.append(',');
            sb.append(id);
        }
        return sb.toString();
    }

    /** 收藏夹列表 + 该视频是否已收藏（接口带 rid/type 时返回 fav_state） */
    private List<FavFolderWithState> fetchFavFoldersWithState(long mid, long aid) {
        List<FavFolderWithState> out = new ArrayList<>();
        try {
            String json = biliGet("https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=" + mid
                    + "&rid=" + aid + "&type=2");
            if (!json.contains("\"code\":0")) return out;
            int listIdx = json.indexOf("\"list\":[");
            if (listIdx < 0) return out;
            int arrStart = json.indexOf('[', listIdx);
            int arrEnd = findJsonArrayEnd(json, arrStart);
            if (arrEnd < 0) return out;
            List<String> objs = new ArrayList<>();
            sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
            for (String obj : objs) {
                long fid = findLong(obj, "\"id\"");
                String t = findString(obj, "title");
                long mc = findLong(obj, "\"media_count\"");
                long favState = findLong(obj, "\"fav_state\"");
                if (fid > 0 && t != null && !t.isEmpty()) {
                    FavFolderWithState f = new FavFolderWithState();
                    f.id = fid;
                    f.title = t;
                    f.count = (int) mc;
                    f.faved = favState == 1;
                    out.add(f);
                }
            }
        } catch (Exception e) {
            System.out.println("[fav] list-all 获取失败: " + e.getMessage());
        }
        return out;
    }

    /** 收藏夹条目 + 当前视频是否已收藏 */
    private static class FavFolderWithState {
        long id;
        String title;
        int count;
        boolean faved;
    }

    private String biliGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(20_000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        conn.setRequestProperty("Referer", "https://www.bilibili.com/");
        if (biliCookie != null && !biliCookie.isBlank()) conn.setRequestProperty("Cookie", biliCookie);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } finally {
            conn.disconnect();
        }
        return sb.toString();
    }

    private String biliPostForm(String urlStr, Map<String, String> form) throws Exception {
        return biliPostForm(urlStr, form, "https://www.bilibili.com/");
    }

    /** referer 可指定：写接口（点赞等）必须带来源页，否则容易被风控拦成 -352 */
    private String biliPostForm(String urlStr, Map<String, String> form, String referer) throws Exception {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(java.net.URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(java.net.URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8));
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(20_000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        conn.setRequestProperty("Referer",
                (referer == null || referer.isBlank()) ? "https://www.bilibili.com/" : referer);
        conn.setRequestProperty("Origin", "https://www.bilibili.com");
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        if (biliCookie != null && !biliCookie.isBlank()) conn.setRequestProperty("Cookie", biliCookie);
        try (java.io.OutputStream os = conn.getOutputStream()) {
            os.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } finally {
            conn.disconnect();
        }
        return sb.toString();
    }

    private static String cookieValue(String cookie, String key) {
        if (cookie == null) return null;
        for (String kv : cookie.split(";")) {
            String s = kv.trim();
            if (s.startsWith(key + "=")) return s.substring(key.length() + 1);
        }
        return null;
    }

    private void showSimpleAlert(String msg) {
        if (!javafx.application.Platform.isFxApplicationThread()) {
            javafx.application.Platform.runLater(() -> showSimpleAlert(msg));
            return;
        }
        Alert a = new Alert(Alert.AlertType.INFORMATION);
        a.setTitle("提示");
        a.setHeaderText(null);
        a.setContentText(msg);
        if (primaryStage != null) a.initOwner(primaryStage);
        a.show();
    }

    /**
     * ★ 拖动/点击 Slider 后跳转到目标位置
     */
    private void seekFromSlider() {
        if (lastKnownTotal <= 0 || audioPlayer == null) return;
        double targetMs = progressSlider.getValue();
        leftTime.setText(formatTime(targetMs) + " / " + formatTime(lastKnownTotal));
        try {
            audioPlayer.seekTo(targetMs);
        } catch (Exception e) {
            System.out.println("[seek] 跳转失败: " + e.getMessage());
        }
    }

    private void setCoverImage(Image img) {
        if (img == null) {
            leftCoverImg.set(null);
            leftCover.setViewport(null);
            return;
        }
        double srcW = img.getWidth();
        double srcH = img.getHeight();
        if (srcW > 0 && srcH > 0) {
            double wantW = srcH * 4.0 / 3.0;
            double regionW = wantW;
            if (regionW > srcW) regionW = srcW;
            int ix = (int) Math.round((srcW - regionW) / 2.0);
            int iy = 0;
            int rw = (int) Math.round(regionW);
            int rh = (int) Math.round(srcH);
            leftCover.setViewport(new Rectangle2D(ix, iy, rw, rh));
        } else {
            leftCover.setViewport(null);
        }
        leftCoverImg.set(img);
    }

    private void loadAndSetCover(String bvid) {
        if (bvid == null || bvid.isEmpty() || bvid.startsWith("local:")) {
            setCoverImage(null);
            leftCoverBvid = null;
            if (lyricView != null) lyricView.setLyric(null);
            return;
        }
        leftCoverBvid = bvid;
        foliaCoverUrl = null;   // 切歌先清旧封面，等新封面 URL 取回再填
        setCoverImage(null);

        new Thread(() -> {
            String picUrl = fetchVideoCoverPic(bvid);
            if (picUrl == null) return;
            foliaCoverUrl = picUrl;   // 缓存给 Folia 注入（不影响原有封面显示）
            final String fbvid = bvid;
            Image img = new Image(picUrl, 0, 0, false, true, true);
            Platform.runLater(() -> {
                if (!fbvid.equals(leftCoverBvid)) return;
                setCoverImage(img);
            });
        }).start();
    }

    /**
     * 为当前曲目加载歌词。必须在 leftTitle 更新之后调用：
     * 各处都是先 loadAndSetCover 再 setText(leftTitle)，
     * 若在 loadAndSetCover 里取标题，拿到的是上一首的（首次播放时甚至是 BV 号）。
     *
     * <p>用视频标题而非 BV 号去搜：BiliUidLyricService 是按歌名去各音乐平台匹配的，
     * B 站视频标题常带"【翻唱】""(Live)"之类噪音，成功率低于完美但显著优于 BV 号。
     */
    private void loadLyricForCurrent() {
        if (lyricView == null || currentBvid == null) return;

        String query;
        // 用逻辑歌名（非 Unicode 数学字形）去搜，否则特殊字符会导致搜不到
        String title = currentResolvedTitle;
        boolean hasTitle = title != null && !title.isBlank()
                && !title.equals(currentBvid) && !title.equals("加载中...");

        if (hasTitle) {
            // 必须清洗后再搜：BiliUidLyricService 只在 BV/av/URL/UID 分支调用 cleanTitle，
            // 传纯歌名时是原样拿去搜的。B站标题常带"【翻唱】""(Live)""官方MV"之类噪音，
            // 不清洗的话几乎搜不到。
            String cleaned = BiliUidLyricService.cleanTitle(title);
            query = (cleaned == null || cleaned.isBlank()) ? title : cleaned;
            // 书名号/方括号里的内容才是真曲名，若清洗结果仍是整句则退回原标题
            if (query.equals(title)) {
                java.util.regex.Matcher m =
                        java.util.regex.Pattern.compile("《([^》]+)》").matcher(title);
                if (m.find()) query = m.group(1).trim();
            }
        } else {
            query = currentBvid;
        }
        currentLyricQuery = query;
        // 平台来源（网易云 → 酷狗 → QQ）都没搜到歌词时，最后退回本视频自带的 B 站字幕（AI 字幕/CC）；
        // 未登录时接口拿不到字幕，自然跳过这一步。
        final String bvidForSub = currentBvid;
        final boolean canSubtitle = bvidForSub != null && !bvidForSub.isBlank()
                && !bvidForSub.startsWith("local:")          // 本地歌曲没有 B 站字幕可拿
                && biliCookie != null && !biliCookie.isBlank();
        // 切到下一首时，新歌词由 LyricView 从最底部向上缓动滚入（换歌转场在 LyricView 内处理），
        // 不再硬跳到顶部。
        lyricView.loadLyric(query, lyricSourceOrder, false,
                canSubtitle ? () -> fetchBiliSubtitleLines(bvidForSub) : null);
        // 偏移已烘焙进该首歌的本地歌词文件；这里把"当前偏移"回显为文件里记录的累计偏移，
        // 不再盲目清零，否则切歌/重启后面板上会显示 +0.00s 而歌词其实已偏移。
        lyricSessionOffset = lyricView.getAppliedOffset();
        updateOffsetLabel();
        // 切歌后无条件刷新来源列表：无论设置面板开/关都更新后台数据，
        // 面板开着立即看到新来源，关着时下次打开也已是新曲目数据。
        refreshLyricSources();
    }

    /**
     * 读取视频自带的字幕（B 站 AI 字幕 / UP 主上传的 CC），转成歌词行。
     * 流程：view 接口取 cid → player/v2 取 subtitles 列表 → 挑中文字幕下载 JSON
     * （body 里每条是 {from,to,content}，单位秒）→ 转成歌词行。任何一步失败都返回空列表，
     * 由调用方回退到按歌名搜音乐平台。AI 字幕需要登录态，未登录时接口不会返回字幕。
     */
    private List<LyricView.LyricLine> fetchBiliSubtitleLines(String bvid) {
        List<LyricView.LyricLine> out = new ArrayList<>();
        try {
            long cid = cidOf(bvid);
            if (cid <= 0) return out;
            String json = biliGet("https://api.bilibili.com/x/player/v2?bvid=" + bvid + "&cid=" + cid);
            int idx = json.indexOf("\"subtitles\":");
            if (idx < 0) return out;                       // 该视频没有字幕
            int arrStart = json.indexOf('[', idx);
            if (arrStart < 0) return out;
            int arrEnd = findJsonArrayEnd(json, arrStart);
            if (arrEnd < 0) return out;
            List<String> objs = new ArrayList<>();
            sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
            String url = null;
            // 优先中文（ai-zh=AI 中文，zh-CN/zh-Hans=人工字幕），否则退回第一个可用字幕
            for (String obj : objs) {
                String lan = findString(obj, "lan");
                String su = findString(obj, "subtitle_url");
                if (su == null || su.isBlank()) continue;
                if (url == null) url = su;
                if (lan != null && (lan.startsWith("ai-zh") || lan.startsWith("zh"))) { url = su; break; }
            }
            if (url == null) return out;
            if (url.startsWith("//")) url = "https:" + url;
            else if (url.startsWith("http://")) url = "https://" + url.substring(7);
            String sub = biliGet(url);                     // 字幕 JSON，接口返回的是协议相对地址
            int bodyIdx = sub.indexOf("\"body\":");
            if (bodyIdx < 0) return out;
            int bStart = sub.indexOf('[', bodyIdx);
            if (bStart < 0) return out;
            int bEnd = findJsonArrayEnd(sub, bStart);
            if (bEnd < 0) return out;
            List<String> bodies = new ArrayList<>();
            sliceJsonObjects(sub.substring(bStart, bEnd), bodies);
            for (String o : bodies) {
                String text = extractJsonStr(o, "content");
                if (text == null) continue;
                text = text.replace('\n', ' ').trim();
                if (text.isEmpty()) continue;
                double from = jsonDouble(o, "from");
                double to = jsonDouble(o, "to");
                if (to <= from) to = from + 1.0;
                out.add(new LyricView.LyricLine(text, from, to));
            }
            System.out.println("[lyric] B站字幕 " + bvid + " → " + out.size() + " 行");
        } catch (Exception e) {
            System.out.println("[lyric] 读取B站字幕失败: " + e.getMessage());
        }
        return out;
    }

    /** 取视频首个分P的 cid（音乐视频只有一 P，字幕接口按 cid 给） */
    private long cidOf(String bvid) {
        try {
            String json = biliGet("https://api.bilibili.com/x/web-interface/view?bvid=" + bvid);
            Long cid = findStringLong(json, "\"cid\"");
            return cid == null ? 0L : cid;
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 读 JSON 里的浮点数字段（字幕的 from/to 是秒，带小数） */
    private static double jsonDouble(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*(-?[0-9]+(?:\\.[0-9]+)?)")
                .matcher(json);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    // ==================== 播放页歌名编辑 ====================
    /** 歌名存储键：B站视频用 bvid，内置曲目用 "song:<原标题>" */
    private String titleStorageKey(String bvid, String originalTitle) {
        if (bvid != null && !bvid.isEmpty()) return bvid;
        return "song:" + (originalTitle == null ? "" : originalTitle);
    }
    /** 返回应显示的歌名：有自定义则优先，否则原标题 */
    private String resolveTitle(String bvid, String originalTitle) {
        if (originalTitle == null) return "";
        String v = customTitles.get(titleStorageKey(bvid, originalTitle));
        return v != null ? v : originalTitle;
    }
    /** 统一设置播放页大标题，并记住当前歌名的存储键/原值/显示值，供编辑与歌词搜索使用 */
    private void applyLeftTitle(String bvid, String originalTitle) {
        if (leftTitle.isFocused()) cancelTitleEdit();   // 切歌前若正在编辑，先还原
        currentTitleKey = titleStorageKey(bvid, originalTitle);
        currentOriginalTitle = originalTitle;
        currentResolvedTitle = resolveTitle(bvid, originalTitle);
        leftTitle.setText(currentResolvedTitle);
        leftTitle.setPrefColumnCount(Math.max(10, currentResolvedTitle.length() + 2));
        leftTitle.setEditable(currentTitleKey != null);
        applyLeftTitleFont();
        refreshVideoActions(bvid);
    }
    /** 英文歌名用 Unicode 数学粗斜体显示，中文/混合歌名用系统默认字体；编辑态一律显示逻辑文字 */
    private void applyLeftTitleFont() {
        leftTitle.setFont(Font.font(Font.getDefault().getFamily(), FontWeight.BOLD, 20 * uiFontScale));
        if (isEnglishTitle(currentResolvedTitle) && !leftTitle.isFocused()) {
            // 数学粗斜体靠字形本身，字体族不影响显示，仅固定字号字重
            String shown = toMathBoldItalic(currentResolvedTitle);
            if (!shown.equals(leftTitle.getText())) leftTitle.setText(shown);
        } else if (!currentResolvedTitle.equals(leftTitle.getText())) {
            // 非英文或正在编辑：展示逻辑文字（保证可正常编辑、歌词按原词搜索）
            leftTitle.setText(currentResolvedTitle);
        }
    }
    /** 把 ASCII 字母/数字转成 Unicode 数学粗斜体字形（digit 取粗体数字，标点/空格原样保留） */
    private static String toMathBoldItalic(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') sb.appendCodePoint(0x1D468 + (c - 'A'));
            else if (c >= 'a' && c <= 'z') sb.appendCodePoint(0x1D482 + (c - 'a'));
            else if (c >= '0' && c <= '9') sb.appendCodePoint(0x1D43F + (c - '0'));
            else sb.append(c);
        }
        return sb.toString();
    }
    /** 判断歌名是否为"纯英文"（含拉丁字母与常见标点，不含中日韩字符） */
    private static boolean isEnglishTitle(String s) {
        if (s == null || s.isBlank()) return false;
        int latin = 0, cjk = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0x3400 && c <= 0x4DBF) || (c >= 0x4E00 && c <= 0x9FFF)
                    || (c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x3040 && c <= 0x30FF)) {
                cjk++;                       // 中日韩（含汉字/假名/谚文）视为非英文
            } else if (Character.isLetter(c)) {
                latin++;
            }
        }
        return cjk == 0 && latin > 0;
    }
    /** 失焦/回车提交，Esc 取消。直接编辑 leftTitle 本身（无弹出输入框） */
    private void commitTitleEdit() {
        if (currentTitleKey == null || currentResolvedTitle == null) return;
        String newText = leftTitle.getText().trim();
        if (newText.equals(currentResolvedTitle)) return;        // 没改动，跳过
        if (newText.isEmpty()) { leftTitle.setText(currentResolvedTitle); return; }
        if (newText.equals(currentOriginalTitle)) {
            customTitles.remove(currentTitleKey);
            leftTitle.setText(currentOriginalTitle);
            currentResolvedTitle = currentOriginalTitle;
        } else {
            customTitles.put(currentTitleKey, newText);
            leftTitle.setText(newText);
            currentResolvedTitle = newText;
            if (currentFavVideo != null) currentFavVideo.title = newText;
            updatePlaylistRowTitle(currentTitleKey, newText);
        }
        applyLeftTitleFont();    // 改名后按新歌名（英文/中文）刷新字体
        saveSettings();
        loadLyricForCurrent();   // 用修改后的歌名重新搜歌词
    }
    private void cancelTitleEdit() {
        if (currentResolvedTitle != null) {
            leftTitle.setText(currentResolvedTitle);
            applyLeftTitleFont();   // 还原为数学粗斜体 / 系统默认显示
        }
    }
    /** 同步更新左侧播放列表里对应行的歌名 */
    private void updatePlaylistRowTitle(String bvid, String newTitle) {
        if (listContainer == null) return;
        for (var node : listContainer.getChildren()) {
            if (!(node instanceof Node n)) continue;
            if (bvid.equals(n.getProperties().get("bvid"))) {
                Object lbl = n.getProperties().get("titleLabel");
                if (lbl instanceof Label l) l.setText(newTitle);
            }
        }
    }

    /**
     * 按"播放页显示"设置切换右侧区域内容：歌词 / 播放列表。
     *
     * <p>歌词模式下才让 LyricView 跑动画（它内部有个 15fps 的滚动缓动循环），
     * 切到播放列表就停掉，不做无用功。
     */
    private void applyPlayPageDisplay() {
        boolean showLyric = "歌词".equals(playPageDisplay);
        if (rightBorderPane == null) return;
        lyricModeActiveProp.set(showLyric);

        if (rightBorderPane != null) {
            // 右侧面板保持透明，淡蓝由常驻 bgBlue 层提供（随「浅蓝背景不透明度」实时变化）；
            // 歌词模式同理交给 bgBlue，整片铺蓝且同样受不透明度控制，避免把后台蓝层完全盖死
            rightBorderPane.setStyle("-fx-background-color:transparent;");
            // 歌词模式下让歌词区顶到上下边缘：去掉右侧面板与歌词层的上下内边距（保留左右），
            // 否则顶部标题占位 + 两层内边距会让歌词区上下都离边一截，像被截掉
            rightBorderPane.setPadding(showLyric ? new Insets(0, 12, 0, 10) : new Insets(12, 12, 12, 10));
        }
        if (playlistLayer != null) {
            playlistLayer.setVisible(!showLyric);
            playlistLayer.setManaged(!showLyric);
            playlistLayer.setMouseTransparent(showLyric);
        }
        if (rightLyricLayer != null) {
            rightLyricLayer.setVisible(showLyric);
            rightLyricLayer.setManaged(showLyric);
            // 歌词层自身的内边距也去掉，让歌词画布真正铺到上下边缘
            rightLyricLayer.setPadding(showLyric ? Insets.EMPTY : new Insets(10));
        }
        if (lyricGearBtn != null) {
            // 列表模式也保留歌词设置入口（列表模式下同样可以调歌词样式/来源/偏移）
            lyricGearBtn.setVisible(true);
            lyricGearBtn.setManaged(true);
        }
        if (foliaBtn != null) {
            // 列表模式同样保留 Folia 入口
            foliaBtn.setVisible(true);
            foliaBtn.setManaged(true);
        }
        if (playlistTitleLabel != null) {
            if (showLyric) {
                // 歌词模式：清空标题并取消占位，把顶部空间让给歌词区
                playlistTitleLabel.setText("");
                playlistTitleLabel.setManaged(false);
                playlistTitleLabel.setVisible(false);
            } else {
                playlistTitleLabel.setText(syncedFolderTitle != null ? syncedFolderTitle : "暂无歌单");
                playlistTitleLabel.setManaged(true);
                playlistTitleLabel.setVisible(true);
            }
        }

        if (rightStack != null) {
            // 索引 0 是内容层（列表/歌词），索引 1 是常驻的齿轮/F 覆盖层
            Node target = showLyric ? rightLyricLayer : playlistLayer;
            if (target != null) {
                if (rightStack.getChildren().isEmpty()) {
                    rightStack.getChildren().add(target);
                } else if (rightStack.getChildren().get(0) != target) {
                    rightStack.getChildren().set(0, target);
                }
            }
        }

        if (lyricView == null) return;
        if (showLyric) {
            lyricView.start();
            if (!lyricView.hasLyric()) loadLyricForCurrent();
        } else {
            lyricView.pause();
        }
    }

    // ===================== 歌词设置面板 =====================

    /** 构建歌词设置面板（齿轮按钮点击后浮动在窗口右侧展开；"可选来源"可收起、列表内部可滚动） */
    private VBox buildLyricSettingsPanel() {
        // 浮动在歌词区右侧的卡片：固定宽度，整体高度按内容自适应
        // 使用与主窗口一致的倒角 RADIUS + 透明背景窗口，呈现圆角
        VBox panel = new VBox(14);
        panel.setPadding(new Insets(0));
        panel.setPrefWidth(340);
        panel.setMaxWidth(340);
        panel.setMaxSize(340, Double.MAX_VALUE);
        panel.getStyleClass().add("lyric-panel");

        // 头部（无关闭按钮：由齿轮按钮再次点击关闭）
        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);
        lyricTitleLabel = new Label("歌词设置");
        lyricTitleLabel.getStyleClass().add("lyric-title");
        header.getChildren().add(lyricTitleLabel);

        // 时间偏移
        VBox offsetCard = makeCard("时间偏移（调整后直接保存完整歌词）");
        HBox offsetRow = new HBox(10);
        offsetRow.setAlignment(Pos.CENTER_LEFT);
        Button minusBtn = new Button("− 0.25s");
        Button plusBtn = new Button("+ 0.25s");
        stylePillBtn(minusBtn);
        stylePillBtn(plusBtn);
        lyricOffsetLabel = new Label("当前偏移 +0.00s");
        lyricOffsetLabel.getStyleClass().add("lyric-sub");
        HBox.setHgrow(lyricOffsetLabel, Priority.ALWAYS);
        minusBtn.setOnAction(e -> {
            lyricSessionOffset -= 0.25;
            try { if (lyricView != null) lyricView.applyOffset(250); } catch (Exception ex) { ex.printStackTrace(); }
            if (useLyricRendererFX && LyricRendererFX.isShowing()) LyricRendererFX.applyOffset(0.25);
            updateOffsetLabel();
        });
        plusBtn.setOnAction(e -> {
            lyricSessionOffset += 0.25;
            try { if (lyricView != null) lyricView.applyOffset(-250); } catch (Exception ex) { ex.printStackTrace(); }
            if (useLyricRendererFX && LyricRendererFX.isShowing()) LyricRendererFX.applyOffset(-0.25);
            updateOffsetLabel();
        });
        offsetRow.getChildren().addAll(minusBtn, lyricOffsetLabel, plusBtn);
        offsetCard.getChildren().add(offsetRow);

        // 可选来源：整块可收起（点标题）；列表内部可滚动。
        // 候选变多后不再把面板无限撑高，底部内容也不会被裁掉够不到。
        VBox sourceCard = new VBox(10);
        sourceCard.getStyleClass().add("lyric-card");
        Label sourceTitle = new Label("可选来源（展开查看，选用后保存完整歌词）");
        sourceTitle.getStyleClass().add("lyric-card-title");
        Label sourceArrow = new Label("▾");
        sourceArrow.getStyleClass().add("lyric-arrow");
        HBox sourceHead = new HBox(6, sourceTitle, sourceArrow);
        sourceHead.setAlignment(Pos.CENTER_LEFT);
        sourceHead.setCursor(Cursor.HAND);
        sourceCard.getChildren().add(sourceHead);

        lyricSourceList = new VBox(8);
        ScrollPane sourceScroll = new ScrollPane(lyricSourceList);
        lyricSourceScroll = sourceScroll;   // 供 fitLyricSettingsStage 按主窗口高度收缩列表区
        sourceScroll.setFitToWidth(true);
        sourceScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        sourceScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        sourceScroll.setPannable(true);
        sourceScroll.setPrefHeight(SOURCE_LIST_MAX_H);
        sourceScroll.setMinHeight(60);
        sourceScroll.setMaxHeight(SOURCE_LIST_MAX_H);
        attachSmoothVerticalScroll(sourceScroll);
        sourceScroll.setStyle("-fx-background-color: transparent;");
        StackPane sourceWrap = wrapWithEdgeFade(sourceScroll, theme("panel"));   // 来源列表上下边缘渐隐
        attachBackToTop(sourceWrap, sourceScroll);
        // 高度跟随列表设置（fitLyricSettingsStage 会按主窗口高度动态改列表区高度）
        sourceWrap.prefHeightProperty().bind(sourceScroll.prefHeightProperty());
        sourceWrap.minHeightProperty().bind(sourceScroll.minHeightProperty());
        sourceWrap.maxHeightProperty().bind(sourceScroll.maxHeightProperty());
        VBox sourceBody = new VBox(0);
        sourceBody.getChildren().add(sourceWrap);
        sourceCard.getChildren().add(sourceBody);

        // 收起/展开：箭头旋转 + 高度动画（复用 animateMaxHeight）
        final boolean[] srcExpanded = {true};
        final DoubleProperty srcRot = new SimpleDoubleProperty(90);
        sourceArrow.rotateProperty().bind(srcRot);
        final Timeline srcTl = new Timeline();
        sourceHead.setOnMouseClicked(e -> {
            srcExpanded[0] = !srcExpanded[0];
            srcRot.set(srcExpanded[0] ? 90 : 0);
            srcTl.getKeyFrames().setAll(new KeyFrame(Duration.millis(200),
                    new KeyValue(srcRot, srcExpanded[0] ? 90.0 : 0.0, Interpolator.EASE_OUT)));
            srcTl.play();
            animateMaxHeight(sourceBody, srcExpanded[0]);
        });

        // 导入
        VBox importCard = makeCard("");
        Button importBtn = new Button("导入");
        importBtn.getStyleClass().add("lyric-import");
        importBtn.setMaxWidth(Double.MAX_VALUE);
        importBtn.setCursor(Cursor.HAND);
        attachTapFeedback(importBtn);
        importBtn.setOnAction(e -> importLyricFile());
        importCard.getChildren().add(importBtn);

        VBox content = new VBox(12, offsetCard, sourceCard, importCard);
        // 只有"可选来源"内部用 ScrollPane 滚动，其余内容直接全显示
        panel.getChildren().addAll(header, content);
        return panel;
    }

    private VBox makeCard(String title) {
        VBox card = new VBox(10);
        card.setPadding(new Insets(0));
        card.getStyleClass().add("lyric-card");
        if (title != null && !title.isEmpty()) {
            Label t = new Label(title);
            t.getStyleClass().add("lyric-card-title");
            card.getChildren().add(t);
        }
        return card;
    }

    private void stylePillBtn(Button b) {
        b.getStyleClass().add("lyric-pill");
        b.setCursor(Cursor.HAND);
        attachTapFeedback(b);
    }

    /** 点击缩放/微透明的丝滑反馈（hover 放大、press 缩小） */
    private void attachTapFeedback(javafx.scene.Node n) {
        n.setOnMouseEntered(e -> scaleTo(n, 1.02, 90));
        n.setOnMouseExited(e -> scaleTo(n, 1.0, 90));
        n.setOnMousePressed(e -> scaleTo(n, 0.98, 70));
        n.setOnMouseReleased(e -> scaleTo(n, 1.02, 70));
    }

    private void scaleTo(javafx.scene.Node n, double s, int ms) {
        ScaleTransition st = new ScaleTransition(Duration.millis(ms), n);
        st.setToX(s);
        st.setToY(s);
        st.play();
    }

    private void updateOffsetLabel() {
        if (lyricOffsetLabel != null) {
            lyricOffsetLabel.setText(String.format("当前偏移 %+.2fs", lyricSessionOffset));
        }
    }

    private void toggleLyricSettings() {
        if (lyricSettingsStage != null && lyricSettingsStage.isShowing()) {
            closeLyricSettings();
        } else {
            openLyricSettings();
        }
    }

    private void openLyricSettings() {
        if (primaryStage == null) return;
        // 设置面板只构建一次（单例）：浮动窗口 lyricSettingsStage 在首次打开时
        // new Scene(lyricSettingsPanel)，之后复用同一实例，避免切回播放页重建页面后
        // 窗口仍指向旧面板、导致来源列表不刷新、偏移按钮作用不到当前 LyricView。
        if (lyricSettingsPanel == null) lyricSettingsPanel = buildLyricSettingsPanel();
        // 注意：不再在此处重置 lyricSessionOffset，否则每次打开面板都会把已保存的偏移显示清零。
        // 偏移已写入歌词文件，这里只更新标签以反映当前累计值。
        updateOffsetLabel();
        refreshLyricSources();

        if (lyricSettingsStage == null) {
            lyricSettingsStage = new Stage();
            lyricSettingsStage.initOwner(primaryStage);
            // 非模态：不挡住主窗口交互
            lyricSettingsStage.initModality(Modality.NONE);
            // 与主窗口一致的透明窗口：圆角由面板 CSS 绘制，无系统标题栏/关闭按钮
            lyricSettingsStage.initStyle(StageStyle.TRANSPARENT);
            // 附加到主窗口：锁定大小、锁定位置，跟随主窗口移动
            lyricSettingsStage.setResizable(false);
            lyricSettingsStage.setScene(new Scene(lyricSettingsPanel));
            lyricSettingsStage.getScene().setFill(Color.TRANSPARENT);
            // 套用统一蓝白样式（与主窗口同一套 CSS，保持一致）
            try {
                lyricSettingsStage.getScene().getStylesheets()
                        .add(getClass().getResource("/pcl_style.css").toExternalForm());
            } catch (Exception ignored) {}
            lyricSettingsStage.setWidth(340);
            lyricSettingsStage.sizeToScene();   // 以完整内容尺寸显示，不裁剪、不滚动
            // 不设置 alwaysOnTop：作为主窗口的所属子窗口(initOwner)，默认显示在主窗口之上，
            // 但不会强制压住其它应用程序窗口，避免"叠加在所有窗口顶层"的问题。
            // 主窗口移动/缩放时，设置窗口同步贴在其右侧（位置锁定，不独立移动）
            primaryStage.xProperty().addListener((o, ov, nv) -> { followPrimary(); updateLyricTitleContrast(); });
            primaryStage.yProperty().addListener((o, ov, nv) -> { followPrimary(); updateLyricTitleContrast(); });
            primaryStage.widthProperty().addListener((o, ov, nv) -> followPrimary());
        }
        // 沿主窗口最右边向右延伸出去：x 贴主窗口右缘 + 小间隙，y 与主窗口对齐
        // 直接显示，不做渐入/滑入动画（仿设置页的即时切换）
        double targetX = primaryStage.getX() + primaryStage.getWidth() + 6;
        double targetY = primaryStage.getY();
        lyricSettingsStage.setX(targetX);
        lyricSettingsStage.setY(targetY);
        lyricSettingsStage.setOpacity(1);
        lyricSettingsPanel.setScaleX(1);
        lyricSettingsPanel.setScaleY(1);
        lyricSettingsStage.show();
        // 标题按背后实际背景自适应黑白：先立即采样（强制绕过节流，避免停在旧色），
        // 再延迟一小段兜底重采，应对窗口刚就位/定位的瞬间，且不会被节流吞掉
        lastContrastSample = 0;
        updateLyricTitleContrast();
        new Timeline(new KeyFrame(Duration.millis(160), e -> updateLyricTitleContrast())).play();
    }

    /**
     * 根据标题背后真实屏幕像素的亮度，自动把"歌词设置"设为深色或白色，保证在任意背景下可读。
     * 采样舞台顶部中央的纯背景区域（标题上方），避开文字本身。
     */
    private void updateLyricTitleContrast() {
        if (lyricTitleLabel == null || lyricSettingsStage == null || !lyricSettingsStage.isShowing()) return;
        long now = System.currentTimeMillis();
        if (now - lastContrastSample < 120) return;   // 节流，避免频繁截图
        lastContrastSample = now;
        try {
            if (screenRobot == null) screenRobot = new java.awt.Robot();
            int sx = (int) (lyricSettingsStage.getX() + lyricSettingsStage.getWidth() / 2);
            int sy = (int) lyricSettingsStage.getY() + 1;   // 标题上方纯背景区，避开文字
            java.awt.image.BufferedImage img =
                    screenRobot.createScreenCapture(new java.awt.Rectangle(sx - 3, sy, 6, 4));
            long sum = 0;
            int n = img.getWidth() * img.getHeight();
            for (int i = 0; i < img.getWidth(); i++)
                for (int j = 0; j < img.getHeight(); j++) {
                    int rgb = img.getRGB(i, j);
                    int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                    sum += (0.299 * r + 0.587 * g + 0.114 * b);
                }
            double lum = sum / (double) Math.max(n, 1);
            // 浅背景（亮）→ 深色字；深背景（暗）→ 白色字（平滑过渡）
            setTitleFillSmooth(lum > 140 ? themeColor("titleDark") : Color.WHITE);
        } catch (Throwable t) {
            // 截图失败（无头/无权限等）则维持默认深色，不影响功能
        }
    }

    /** 平滑地把标题颜色从当前值过渡到目标色，避免黑白突兀跳变 */
    private void setTitleFillSmooth(Color target) {
        if (lyricTitleLabel == null || target == null) return;
        if (target.equals(lyricTitleColor)) return;
        final Color from = lyricTitleColor;
        final Color to = target;
        lyricTitleColor = target;
        if (lyricTitleAnim != null) lyricTitleAnim.stop();
        final DoubleProperty p = new SimpleDoubleProperty(0);
        p.addListener((o, ov, nv) -> {
            double t = nv.doubleValue();
            double r = from.getRed()   + (to.getRed()   - from.getRed())   * t;
            double g = from.getGreen() + (to.getGreen() - from.getGreen()) * t;
            double b = from.getBlue()  + (to.getBlue()  - from.getBlue())  * t;
            double a = from.getOpacity()+ (to.getOpacity()- from.getOpacity())* t;
            lyricTitleLabel.setTextFill(new Color(r, g, b, a));
        });
        lyricTitleAnim = new Timeline(
                new KeyFrame(Duration.millis(220), new KeyValue(p, 1.0, Interpolator.EASE_OUT)));
        lyricTitleAnim.play();
    }

    private void closeLyricSettings() {
        if (lyricSettingsStage == null || !lyricSettingsStage.isShowing()) {
            return;
        }
        lyricSettingsStage.hide();
    }

    // 拖动主窗口时的惯性跟随：用弹簧式动画平滑追到目标位置（类似"MC 的手"的延迟感）
    private final DoubleProperty followTargetX = new SimpleDoubleProperty();
    private final DoubleProperty followTargetY = new SimpleDoubleProperty();
    private DoubleProperty followX;
    private DoubleProperty followY;
    private Timeline followAnim;
    private boolean followInit = false;

    /** 设置窗口始终贴附在主窗口最右边（移动过程中即连续跟随，带轻微惯性延迟） */
    private void followPrimary() {
        if (lyricSettingsStage == null || !lyricSettingsStage.isShowing() || primaryStage == null) return;
        // 实时更新目标：主窗口一移动就更新，动画持续朝目标逼近，拖动过程中即跟随
        followTargetX.set(primaryStage.getX() + primaryStage.getWidth() + 6);
        followTargetY.set(primaryStage.getY());
        if (!followInit) {
            followX = new SimpleDoubleProperty(lyricSettingsStage.getX());
            followY = new SimpleDoubleProperty(lyricSettingsStage.getY());
            followX.addListener((o, ov, nv) -> lyricSettingsStage.setX(nv.doubleValue()));
            followY.addListener((o, ov, nv) -> lyricSettingsStage.setY(nv.doubleValue()));
            // 只在首次启动一次持续动画，之后只改目标值 —— 避免每次事件重启导致"动完才开始"
            followAnim = new Timeline(new KeyFrame(Duration.millis(16), e -> {
                double nx = followX.get() + (followTargetX.get() - followX.get()) * 0.35;
                double ny = followY.get() + (followTargetY.get() - followY.get()) * 0.35;
                followX.set(nx);
                followY.set(ny);
            }));
            followAnim.setCycleCount(Timeline.INDEFINITE);
            followAnim.play();
            followInit = true;
        }
    }

    /**
     * 歌词加载完后让窗口按内容高度自适应（宽度固定 340，不横向加宽），确保完整显示。
     * <p>
     * 关键：浮窗贴在主窗口右侧、顶端与主窗口对齐，所以<b>底部不能超出主窗口的下边缘</b>。
     * 「可选来源」列表展开后浮窗会变高（自然高度约 530px > 主窗口 435px），
     * 超出部分由列表区吸收 —— 列表区内部本来就能滚动，所以内容不会丢，
     * 只是列表可视高度变小，展开时也不会再伸到主窗口外面去。
     */
    private void fitLyricSettingsStage() {
        if (lyricSettingsStage == null || !lyricSettingsStage.isShowing()) return;
        lyricSettingsStage.setWidth(340);          // 宽度锁定，防止横向加宽

        // 列表区可用的最大高度 = 主窗口可见高度 - 固定部分（标题/时间偏移/导入卡/间距等）
        if (primaryStage != null && lyricSourceScroll != null && lyricSettingsPanel != null) {
            lyricSettingsPanel.applyCss();   // 让 prefHeight 带上 CSS 里的内边距
            double cap = primaryStage.getHeight() - SHADOW_M;          // 与主窗口可见下边缘对齐
            double natural = lyricSettingsPanel.prefHeight(340);      // 列表完全展开时的自然高度
            double fixed = natural - lyricSourceScroll.getPrefHeight(); // 除列表区外的固定高度
            double want = Math.max(SOURCE_LIST_MIN_H, Math.min(SOURCE_LIST_MAX_H, cap - fixed));
            lyricSourceScroll.setPrefHeight(want);
            lyricSourceScroll.setMaxHeight(want);
        }

        // 即时贴合内容高度（不做平滑过渡动画）
        lyricSettingsStage.sizeToScene();
        double h = lyricSettingsStage.getHeight();
        if (h < 200) h = 200;
        if (h > 760) h = 760;
        lyricSettingsStage.setHeight(h);
    }

    /** 拉取各来源的前 N 首匹配歌词候选并展示（后台线程，避免卡 UI） */
    private void refreshLyricSources() {
        if (lyricSourceList == null) return;
        lyricSourceList.getChildren().clear();
        final String q = currentLyricQuery;
        if (q == null || q.isBlank()) {
            Label tip = new Label("当前没有可查询的曲目");
            tip.getStyleClass().add("lyric-loading");
            lyricSourceList.getChildren().add(tip);
            return;
        }
        Label loading = new Label("正在从各来源获取歌词...");
        loading.getStyleClass().add("lyric-loading");
        lyricSourceList.getChildren().add(loading);
        // 每次拉取递增序号；只采用最新一次的结果，丢弃过期（重复开关面板）请求
        final int token = ++lyricSourceFetchToken;
        // 当前已加载的歌词（主界面展示的那份）；在线来源拉不到时作为兜底展示，保证列表不空
        final List<LyricView.LyricLine> currentLines =
                (lyricView != null) ? lyricView.getLines() : null;
        new Thread(() -> {
            Map<String, List<BiliUidLyricService.LyricCandidate>> map = null;
            try {
                map = BiliUidLyricService.fetchAllCandidates(q, SOURCE_CANDIDATE_COUNT);
            } catch (Exception ex) {
                // 拉取失败也要兜底，绝不能让列表永远停在"加载中"
                map = null;
            }
            final Map<String, List<BiliUidLyricService.LyricCandidate>> result = map;
            Platform.runLater(() -> {
                if (token != lyricSourceFetchToken) return;   // 已有更新的请求，忽略本次旧结果
                lastCandidateMap = result;
                buildSourceRows(result, currentLines);
            });
        }).start();
    }

    /**
     * 渲染来源列表（每个来源下嵌套展示其候选歌曲）。
     * @param map          在线拉取到的各来源候选（可能为 null / 空）
     * @param currentLines 当前已加载的歌词（兜底：在线拉不到时至少展示当前这一份）
     */
    private void buildSourceRows(Map<String, List<BiliUidLyricService.LyricCandidate>> map,
                                 List<LyricView.LyricLine> currentLines) {
        if (lyricSourceList == null) return;
        lyricSourceList.getChildren().clear();

        // 置顶：本视频自带的 B 站字幕。已缓存的平台歌词不会自动被替换，这里可手动强制改用字幕
        if (currentBvid != null && !currentBvid.isBlank()
                && biliCookie != null && !biliCookie.isBlank()) {
            lyricSourceList.getChildren().add(buildBiliSubtitleRow());
        }

        int liveCount = 0;
        if (map != null) {
            for (Map.Entry<String, List<BiliUidLyricService.LyricCandidate>> en : map.entrySet()) {
                String src = en.getKey();
                List<BiliUidLyricService.LyricCandidate> cands = en.getValue();
                if (cands == null || cands.isEmpty()) continue;
                lyricSourceList.getChildren().add(buildSourceRow(src,
                        BiliUidLyricService.SOURCE_LABEL.getOrDefault(src, src), cands, false));
                liveCount++;
            }
        }

        if (liveCount == 0) {
            // 在线来源为空：先放当前已加载的歌词（作为一个候选），保证列表不为空
            if (currentLines != null && !currentLines.isEmpty()) {
                List<BiliUidLyricService.LyricCandidate> cur = new ArrayList<>();
                cur.add(new BiliUidLyricService.LyricCandidate(null, "当前歌词（已加载）", toServiceLines(currentLines)));
                lyricSourceList.getChildren().add(buildSourceRow("__current__", "当前歌词（已加载）", cur, false));
            } else {
                Label tip = new Label("未找到任何来源歌词");
                tip.getStyleClass().add("lyric-loading");
                lyricSourceList.getChildren().add(tip);
            }
            // 再补上各平台"点击在线获取"入口，方便联网时直接切换
            for (String src : lyricSourceOrder) {
                if (!BiliUidLyricService.SOURCE_LABEL.containsKey(src)) continue;
                lyricSourceList.getChildren().add(
                        buildSourceRow(src, BiliUidLyricService.SOURCE_LABEL.get(src), null, true));
            }
        }
        fitLyricSettingsStage();
    }

    /** 歌词来源列表置顶行：手动读取并应用本视频自带的 B 站字幕（AI 字幕 / CC） */
    private Node buildBiliSubtitleRow() {
        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        head.getStyleClass().add("lyric-row-head");
        Label name = new Label("B站 AI 字幕");
        name.getStyleClass().add("lyric-row-name");
        Label cnt = new Label("");
        cnt.getStyleClass().add("lyric-row-cnt");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button useBtn = new Button("使用");
        useBtn.getStyleClass().add("lyric-use");
        useBtn.setCursor(Cursor.HAND);
        head.getChildren().addAll(name, cnt, sp, useBtn);

        useBtn.setOnAction(e -> {
            final String bvid = currentBvid;
            if (bvid == null || lyricView == null) return;
            useBtn.setDisable(true);
            cnt.setText("正在读取字幕...");
            new Thread(() -> {
                List<LyricView.LyricLine> sub = fetchBiliSubtitleLines(bvid);
                javafx.application.Platform.runLater(() -> {
                    useBtn.setDisable(false);
                    cnt.setText(sub.isEmpty() ? "该视频没有可用字幕" : ("共 " + sub.size() + " 行"));
                    if (sub.isEmpty() || !bvid.equals(currentBvid)) return;
                    lyricView.saveLines(sub);
                    syncLyricRenderer();   // saveLines 不触发 onLoadResult，3D 悬浮窗需手动同步
                    closeLyricSettings();
                });
            }, "bili-subtitle").start();
        });
        return head;
    }

    /** LyricView.LyricLine（秒）→ BiliUidLyricService.LyricLine（毫秒） */
    private List<BiliUidLyricService.LyricLine> toServiceLines(List<LyricView.LyricLine> src) {
        List<BiliUidLyricService.LyricLine> out = new ArrayList<>();
        for (LyricView.LyricLine l : src)
            out.add(new BiliUidLyricService.LyricLine(l.text, (long) (l.start * 1000), (long) (l.end * 1000)));
        return out;
    }

    /**
     * 构建单个来源行（可折叠，内部按候选歌曲分组）。
     * @param cands        该来源的候选列表；每个候选是"搜索该歌名匹配到的某一首歌"的歌词
     * @param fetchOnDemand true 表示在线未拉到，右侧保留「获取」按钮，点击时实时联网拉取该来源的候选；
     *                      已拉到候选的行不再放「展开」按钮，直接点整行展开/收起（箭头指示）
     */
    private VBox buildSourceRow(String src, String label, List<BiliUidLyricService.LyricCandidate> cands,
                                boolean fetchOnDemand) {
        boolean has = cands != null && !cands.isEmpty();
        VBox row = new VBox(0);

        HBox head = new HBox(8);
        head.setAlignment(Pos.CENTER_LEFT);
        head.getStyleClass().add("lyric-row-head");
        Label arrow = new Label("▸");
        arrow.getStyleClass().add("lyric-arrow");
        Label name = new Label(label);
        name.getStyleClass().add("lyric-row-name");
        Label cnt = new Label(has ? ("共 " + cands.size() + " 个候选")
                                  : (fetchOnDemand ? "点击在线获取" : "无歌词"));
        cnt.getStyleClass().add("lyric-row-cnt");
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        head.getChildren().addAll(arrow, name, cnt, sp);
        // 只有"在线获取"的行需要按钮；已拉到候选的行直接点整行展开（不再显示「展开」按钮）
        if (fetchOnDemand) {
            Button fetchBtn = new Button("获取");
            fetchBtn.getStyleClass().add("lyric-use");
            fetchBtn.setCursor(Cursor.HAND);
            fetchBtn.setOnAction(e -> fetchSourceCandidatesAndShow(src));
            head.getChildren().add(fetchBtn);
        }

        // 内容区：每个候选一组（歌名 - 歌手 + 预览 + 各自"使用"）
        VBox content = new VBox(6);
        content.getStyleClass().add("lyric-card");
        content.setPadding(new Insets(8, 10, 8, 14));
        content.setMaxHeight(0);   // 初始收起，动画展开
        if (has) {
            for (BiliUidLyricService.LyricCandidate c : cands) {
                content.getChildren().add(buildCandidateRow(c));
            }
        }
        // 裁剪，让展开/收起时平滑不溢出
        Rectangle clip = new Rectangle();
        clip.widthProperty().bind(content.widthProperty());
        clip.heightProperty().bind(content.heightProperty());
        content.setClip(clip);

        final boolean[] expanded = {false};
        // 箭头用旋转过渡（0°→90°，即 ▸ 变 ▾），比直接换文字自然；
        // 旋转绑定在属性上，动画不触发布局
        final DoubleProperty arrowRot = new SimpleDoubleProperty(0);
        arrow.rotateProperty().bind(arrowRot);
        final Timeline arrowTl = new Timeline();
        Runnable toggle = () -> {
            expanded[0] = !expanded[0];
            arrowRot.set(expanded[0] ? 90 : 0);
            arrowTl.getKeyFrames().setAll(new KeyFrame(Duration.millis(240),
                    new KeyValue(arrowRot, expanded[0] ? 90.0 : 0.0, Interpolator.EASE_OUT)));
            arrowTl.play();
            animateMaxHeight(content, expanded[0]);
        };
        head.setOnMouseClicked(e -> toggle.run());

        row.getChildren().addAll(head, content);
        return row;
    }

    /** 构建单个候选行：歌名 - 歌手 + 前几行预览 + "使用"按钮 */
    private VBox buildCandidateRow(BiliUidLyricService.LyricCandidate c) {
        VBox box = new VBox(2);

        HBox top = new HBox(8);
        top.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label(c.title != null ? c.title : "（未知歌曲）");
        title.getStyleClass().add("lyric-row-name");
        title.setTextOverrun(OverrunStyle.ELLIPSIS);
        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Button useBtn = new Button("使用");
        useBtn.getStyleClass().add("lyric-use");
        useBtn.setCursor(Cursor.HAND);
        top.getChildren().addAll(title, sp, useBtn);
        box.getChildren().add(top);

        // 预览前若干行（每候选只给几行，避免候选多时面板过长）
        int lim = Math.min(c.lines.size(), CANDIDATE_PREVIEW_LINES);
        for (int i = 0; i < lim; i++) {
            Label ln = new Label(c.lines.get(i).text);
            ln.getStyleClass().add("lyric-line-preview");
            ln.setMaxWidth(Double.MAX_VALUE);
            ln.setTextOverrun(OverrunStyle.ELLIPSIS);
            box.getChildren().add(ln);
        }
        Label more = new Label("…（共 " + c.lines.size() + " 行，点击「使用」应用）");
        more.getStyleClass().add("lyric-line-preview");
        more.setStyle(more.getStyle() + "-fx-font-style:italic;");
        box.getChildren().add(more);

        useBtn.setOnAction(e -> {
            if (lyricView == null) return;
            List<LyricView.LyricLine> conv = new ArrayList<>();
            for (BiliUidLyricService.LyricLine l : c.lines)
                conv.add(new LyricView.LyricLine(l.text, l.startMs / 1000.0, l.endMs / 1000.0));
            lyricView.saveLines(conv);
            syncLyricRenderer();   // 手动选歌词后必须同步刷新 3D 悬浮窗（saveLines 不触发 onLoadResult 回调）
            closeLyricSettings();
        });
        return box;
    }

    /**
     * 展开/收起某节点的高度（真动画）。
     * 原实现是一次性 setMaxHeight——名字叫 animate 却并不动画，视觉上是"跳"的。
     * 这里逐帧插值高度，并同步调整歌词设置窗口尺寸，展开/收起都有缓动；
     * 连点时从当前动画值接着走，不会跳回 0。
     */
    private void animateMaxHeight(VBox node, boolean expand) {
        // 动画中的当前高度挂在节点上，供下一次动画取起点
        DoubleProperty cur = (DoubleProperty) node.getProperties().get("mhCur");
        if (cur == null) {
            cur = new SimpleDoubleProperty(node.getMaxHeight());
            node.getProperties().put("mhCur", cur);
            final VBox n = node;
            // 只装一次监听：避免反复调用时监听器累积；height 变化 → 同步 maxHeight 与窗口尺寸
            cur.addListener((obs, o, nv) -> {
                n.setMaxHeight(nv.doubleValue());
                fitLyricSettingsStage();
            });
        }
        Timeline old = (Timeline) node.getProperties().get("mhTL");
        if (old != null) old.stop();

        double to;
        if (!expand) {
            to = 0;
        } else {
            // 量完整高度：maxHeight 会夹住 prefHeight，折叠态（或动画途中）量到的都是当前值甚至 0，
            // 所以先放开到 MAX_VALUE 量一次，量完立刻恢复
            double curH = cur.get();
            node.setMaxHeight(Double.MAX_VALUE);
            double w = node.getWidth();
            to = node.prefHeight(w > 0 ? w : -1);
            node.setMaxHeight(curH);
        }
        double from = cur.get();
        if (Math.abs(from - to) < 0.5) { cur.set(to); return; }

        Timeline tl = new Timeline(new KeyFrame(Duration.millis(240),
                new KeyValue(cur, to, Interpolator.EASE_OUT)));
        node.getProperties().put("mhTL", tl);
        tl.play();
    }

    /** 点击"获取"：实时联网拉取该来源的前 N 首候选并重绘列表（不自动应用，由用户选一个"使用"） */
    private void fetchSourceCandidatesAndShow(String src) {
        final String q = currentLyricQuery;
        if (q == null || q.isBlank() || lyricView == null) return;
        final int token = ++lyricSourceFetchToken;
        final List<LyricView.LyricLine> currentLines = lyricView.getLines();
        new Thread(() -> {
            List<BiliUidLyricService.LyricCandidate> cands = null;
            try {
                cands = BiliUidLyricService.fetchSourceCandidates(q, src, SOURCE_CANDIDATE_COUNT);
            } catch (Exception ignore) {
                cands = null;
            }
            final List<BiliUidLyricService.LyricCandidate> res = cands;
            Platform.runLater(() -> {
                if (token != lyricSourceFetchToken) return;
                if (lastCandidateMap == null) lastCandidateMap = new LinkedHashMap<>();
                lastCandidateMap.put(src, res);
                buildSourceRows(lastCandidateMap, currentLines);
            });
        }).start();
    }

    private void importLyricFile() {
        FileChooser fc = new FileChooser();
        fc.setTitle("导入歌词文件");
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("歌词文件", "*.lrc", "*.txt"),
                new FileChooser.ExtensionFilter("所有文件", "*.*"));
        File f = fc.showOpenDialog(primaryStage);
        if (f == null) return;
        try {
            String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            if (lyricView != null) lyricView.setLyricFromLrc(text);
            closeLyricSettings();
        } catch (Exception ex) {
            System.out.println("[lyric] 导入失败: " + ex.getMessage());
        }
    }

    private BorderPane createRightPlaylist() {
        BorderPane right = new BorderPane();
        // 透明：右侧淡蓝改由常驻 bgBlue 层提供（随页面切换左右滑动）
        right.setStyle("-fx-background-color:transparent;");
        right.setPadding(new Insets(12, 12, 12, 10));

        playlistTitleLabel = new Label();
        playlistTitleLabel.setText(syncedFolderTitle != null ? syncedFolderTitle : "暂无歌单");
        playlistTitleLabel.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;-fx-font-weight:bold;");
        playlistTitleLabel.setPadding(new Insets(0, 0, 10, 4));

        // ---- 播放列表层 ----
        VBox tracksBox = new VBox(6);
        tracksBox.setPadding(new Insets(10));
        // 透明：右侧淡蓝由常驻 bgBlue 层提供，列表直接浮在背景上（不再画外圈边框卡片），
        // 这样「浅蓝背景不透明度」设置能直接作用在播放列表区域的背景上
        tracksBox.setStyle("-fx-background-color:transparent;");
        tracksBox.setAlignment(Pos.TOP_CENTER);

        listContainer = new VBox(4);
        listContainer.setAlignment(Pos.TOP_CENTER);

        playlistScroll = new ScrollPane(listContainer);
        playlistScroll.setFitToWidth(true);
        playlistScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        playlistScroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-border-color:transparent;");
        playlistScroll.setPadding(new Insets(0));
        attachSmoothVerticalScroll(playlistScroll);
        // 列表上下边缘渐隐到右侧淡蓝底色，滚动时内容不会被硬切割
        StackPane playlistWrap = wrapWithEdgeFade(playlistScroll, theme("rightBg"));
        attachBackToTop(playlistWrap, playlistScroll);   // 歌单右下角「回到顶部」
        VBox.setVgrow(playlistWrap, Priority.ALWAYS);

        fillPlaylistInto(listContainer, playlistScroll);

        tracksBox.getChildren().add(playlistWrap);

        // ---- 歌词层 ----
        // 复用 LyricView：它本身就是一块纯歌词画布（节点池 + 外部驱动时间），
        // 放在右侧大区域比挤在左侧封面框里能多显示好几行，也不必再写一套渲染。
        // 整块淡蓝色背景，营造"歌词页"氛围（按需求：用歌词时右边全部淡蓝）。
        VBox lyricLayer = new VBox(6);
        lyricLayer.setPadding(new Insets(10));
        lyricLayer.setStyle("-fx-background-color:transparent;");
        lyricLayer.setAlignment(Pos.TOP_CENTER);

        Label lyricHint = new Label("暂无歌词");
        lyricHint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
        lyricHint.setMouseTransparent(true);
        lyricHint.setVisible(false);

        if (lyricView != null) {
            // 让歌词画布撑满右侧面板：StackPane 里 maxSize 为 MAX 即填满父节点
            lyricView.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
            // 歌词画布本身不需要响应点击，透传即可；但父层/齿轮/设置面板仍保持可交互
            lyricView.setMouseTransparent(true);
            lyricView.setFontSize(lyricFontSize);
            lyricView.setFontFamilies(lyricFontCN, lyricFontEN);
            lyricView.setBold(lyricBold);
            lyricView.setHighlightColor(lyricHighlight);
            // 关键：空态提示只在该显示歌词、且确实没词时才出现。
            // 否则列表模式下它会被错误地叠在播放列表上方显示"暂无歌词"。
            lyricHint.visibleProperty().bind(Bindings.createBooleanBinding(
                    () -> lyricModeActiveProp.get() && !lyricView.hasLyric(),
                    lyricView.hasLyricProperty(), lyricModeActiveProp));
        }

        StackPane lyricBox = new StackPane();
        // 铺满歌词层，使齿轮的角落对齐是相对"整个右侧面板"而非内容小框，
        // 这样"到右边/下边等距"才有意义
        lyricBox.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        if (lyricView != null) {
            // StackPane 不会把子节点拉伸填满，而是按子节点的 pref 尺寸居中。
            // 必须把歌词画布的 pref 显式绑定到面板尺寸，窗口缩放（尤其缩小）时它才会跟着缩小/重排，
            // 否则会出现塌缩错位、歌词溢出蓝色框。面板尺寸由右侧布局决定，与歌词自身无关，无自引用闭环。
            lyricView.prefWidthProperty().bind(lyricBox.widthProperty());
            lyricView.prefHeightProperty().bind(lyricBox.heightProperty());
            lyricBox.getChildren().add(lyricView);
        }
        lyricBox.getChildren().add(lyricHint);

        // 歌词设置按钮（齿轮）：点击展开悬浮设置面板。放在覆盖层里，列表模式也可见
        lyricGearBtn = new Button("⚙");
        lyricGearBtn.setStyle("-fx-background-color:" + rgba(C_PANEL, 0.9) + ";-fx-text-fill:" + C_PRIMARY +
                ";-fx-background-radius:50%;-fx-font-size:18px;-fx-font-weight:bold;-fx-padding:7 12;-fx-cursor:hand;" +
                "-fx-effect:dropshadow(gaussian,rgba(31,41,55,0.15),6,0,0,1);");
        lyricGearBtn.setCursor(Cursor.HAND);
        lyricGearBtn.setVisible(false);
        lyricGearBtn.setManaged(false);
        attachTapFeedback(lyricGearBtn);
        lyricGearBtn.setOnAction(e -> toggleLyricSettings());
        // 移到右下角，并使到右边与下边的距离相等
        StackPane.setAlignment(lyricGearBtn, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(lyricGearBtn, new Insets(0, 4, 20, 0));

        // Folia 全屏歌词视觉入口按钮：放在齿轮上方，强制正方形圆形
        foliaBtn = new Button("F");
        foliaBtn.setStyle("-fx-background-color:" + rgba(C_PANEL, 0.9) + ";-fx-text-fill:" + C_PRIMARY +
                ";-fx-background-radius:50%;-fx-font-size:18px;-fx-font-weight:bold;"
                + "-fx-padding:0;-fx-cursor:hand;"
                + "-fx-effect:dropshadow(gaussian,rgba(31,41,55,0.15),6,0,0,1);");
        foliaBtn.setCursor(Cursor.HAND);
        foliaBtn.setMinSize(42, 42);
        foliaBtn.setPrefSize(42, 42);
        foliaBtn.setMaxSize(42, 42);
        foliaBtn.setVisible(false);
        foliaBtn.setManaged(false);
        attachTapFeedback(foliaBtn);
        foliaBtn.setOnAction(e -> openFoliaFullscreen());
        Tooltip foliaTip = new Tooltip("Folia 全屏歌词 · 原作者 Folia\n(非原创接入，仅用于本地视觉展示)");
        foliaTip.setStyle("-fx-font-size:11px;-fx-background-color:rgba(30,30,30,0.9);-fx-text-fill:" + theme("tooltipText") + ";-fx-padding:6 10;");
        foliaBtn.setTooltip(foliaTip);
        StackPane.setAlignment(foliaBtn, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(foliaBtn, new Insets(0, 4, 64, 0));

        // 歌词设置面板改为惰性单例：首次打开面板时再构建（见 openLyricSettings），
        // 避免每次切回播放页重建页面时产生"旧面板实例"导致来源列表刷新不到、偏移调不动。

        VBox.setVgrow(lyricBox, Priority.ALWAYS);
        lyricLayer.getChildren().add(lyricBox);

        // 齿轮/F 按钮放到覆盖层：列表模式与歌词模式都能看到、可点击。
        // pickOnBounds=false 让空白区域透传，不影响下面列表的点击。
        StackPane panelOverlay = new StackPane();
        panelOverlay.setPickOnBounds(false);
        panelOverlay.getChildren().addAll(lyricGearBtn, foliaBtn);

        // ---- 两层叠放 + 覆盖层，按设置切换可见 ----
        playlistLayer = tracksBox;
        rightLyricLayer = lyricLayer;
        rightBorderPane = right;
        rightStack = new StackPane();
        rightStack.getChildren().addAll(
                lyricModeActiveProp.get() ? lyricLayer : tracksBox, panelOverlay);

        right.setTop(playlistTitleLabel);
        right.setCenter(rightStack);
        applyPlayPageDisplay();
        return right;
    }

    /**
     * 用当前播放列表填充播放页右侧列表（分页懒加载）。
     * 抽成方法是因为启动时收藏夹是异步加载的，数据到达后需要重新填充一次。
     */
    private void fillPlaylistInto(VBox container, ScrollPane scroll) {
        container.getChildren().clear();
        // 注意：列表数据常是异步到达、会二次调用本方法。歌词模式下标题已清空，
        // 这里不能把它又改回收藏夹名（如"单曲"），否则会覆盖 applyPlayPageDisplay 的设置
        if (playlistTitleLabel != null && !lyricModeActiveProp.get()) {
            playlistTitleLabel.setText(syncedFolderTitle != null ? syncedFolderTitle : "暂无歌单");
        }

        playlistData = getCurrentPlaylist();
        if (playlistData == null || playlistData.isEmpty()) {
            Label hint = new Label("请先在「歌单」页选择收藏夹");
            hint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
            hint.setPadding(new Insets(20, 0, 0, 0));
            container.getChildren().add(hint);
            playlistLoadedCount = 0;
            return;
        }

        playlistLoadedCount = 0;
        ensurePlaylistRowsLoaded(Math.min(VIDEO_PAGE_SIZE, playlistData.size()));

        // 该方法会被重复调用（启动时异步加载完收藏夹会再调一次），
        // 必须先摘掉旧的滚动监听，否则监听器累积会导致滚到底部时重复添加行
        if (playlistScrollListener != null) {
            scroll.vvalueProperty().removeListener(playlistScrollListener);
            playlistScrollListener = null;
        }
        playlistScrollListener = (obs, oldVal, newVal) -> {
            if (newVal.doubleValue() >= 0.95 && playlistLoadedCount < playlistData.size()) {
                ensurePlaylistRowsLoaded(Math.min(playlistLoadedCount + VIDEO_PAGE_SIZE, playlistData.size()));
            }
        };
        scroll.vvalueProperty().addListener(playlistScrollListener);
    }

    /**
     * 把播放页列表渲染到至少 targetCount 行。懒加载与"滚动到指定歌曲"共用同一套逻辑。
     */
    private void ensurePlaylistRowsLoaded(int targetCount) {
        if (playlistData == null || listContainer == null) return;
        int end = Math.min(targetCount, playlistData.size());
        for (int i = playlistLoadedCount; i < end; i++) {
            listContainer.getChildren().add(createBiliListRow(playlistData.get(i)));
        }
        if (end > playlistLoadedCount) playlistLoadedCount = end;
    }

    /**
     * 滚动播放页列表，让当前播放的歌曲显示在可视区中央。
     * 自动播放/切歌时列表可能还停在别处，不滚的话当前歌会在视野外。
     */
    private void scrollPlaylistToCurrent() {
        if (playlistScroll == null || listContainer == null) return;
        if (playlistData == null || playlistData.isEmpty() || currentBvid == null) return;

        int idx = -1;
        for (int i = 0; i < playlistData.size(); i++) {
            if (playlistData.get(i).bvid.equals(currentBvid)) { idx = i; break; }
        }
        if (idx < 0) return;

        // 目标行可能还没被渲染（懒加载只渲染了前 30 行），必须先补齐到它
        ensurePlaylistRowsLoaded(idx + 1);

        // idx 在 for 里被赋值，不是 effectively final，lambda 里得用它的副本
        final int targetIdx = idx;
        Platform.runLater(() -> {
            if (targetIdx >= listContainer.getChildren().size() || playlistScroll == null) return;
            Node row = listContainer.getChildren().get(targetIdx);

            // 强制布局，否则刚添加的行 boundsInParent 还是旧值/0
            listContainer.applyCss();
            listContainer.layout();

            double contentH = listContainer.getBoundsInLocal().getHeight();
            double viewportH = playlistScroll.getViewportBounds().getHeight();
            if (contentH <= viewportH || viewportH <= 0) return;  // 内容没超出可视区，无需滚动

            // 让目标行居中
            double rowCenter = row.getBoundsInParent().getMinY()
                    + row.getBoundsInParent().getHeight() / 2.0;
            double target = (rowCenter - viewportH / 2.0) / (contentH - viewportH);
            target = Math.max(0, Math.min(1, target));

            // 与项目其它动效保持一致，用 300ms 缓动画滚动
            Timeline tl = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(playlistScroll.vvalueProperty(), playlistScroll.getVvalue(), Interpolator.EASE_BOTH)),
                    new KeyFrame(Duration.millis(300),
                            new KeyValue(playlistScroll.vvalueProperty(), target, Interpolator.EASE_BOTH))
            );
            tl.play();
        });
    }

    private String unescapeAndCleanTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.trim().isEmpty()) return "未知标题";
        Matcher uMatcher = Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(rawTitle);
        StringBuffer sb = new StringBuffer();
        while (uMatcher.find()) {
            uMatcher.appendReplacement(sb, String.valueOf((char) Integer.parseInt(uMatcher.group(1), 16)));
        }
        uMatcher.appendTail(sb);
        String title = sb.toString();
        title = title.replace("\\/", "/")
                .replace("\\\"", "\"")
                .replace("\\'", "'")
                .replace("\\\\", "\\")
                .replace("\\n", " ")
                .replace("\\t", " ")
                .replace("\\r", " ");
        Matcher bracket = Pattern.compile("《([^》]+)》").matcher(title);
        if (bracket.find()) {
            title = bracket.group(1).trim();
        }
        return title.trim().isEmpty() ? "未知标题" : title.trim();
    }

    /** 从列表行开始播放：queue 非空时锁定该队列（搜索结果），否则按当前展示的收藏夹 */
    private void startPlaybackFromRow(FavVideo video, List<FavVideo> queue) {
        if (video == null) return;
        if (queue != null) playingQueue = queue; else bindQueueFromView(video);
        playTrack(video);
        refreshSearchSelection();
    }

    /**
     * 开始播放一首歌：B 站视频和本地文件（拖入歌单的）共用一套 UI 与队列逻辑。
     * 调用前需先把 playingQueue 处理好（bindQueueFromView / bindPlayingQueue）。
     */
    private void playTrack(FavVideo video) {
        if (video == null || audioPlayer == null) return;
        currentBvid = video.bvid;
        currentFavVideo = video;
        if (video.isLocal()) {
            // 本地文件没有在线封面：清掉旧封面，其余信息全部来自文件名
            setCoverImage(null);
            leftCoverBvid = null;
            foliaCoverUrl = null;
            applyLeftTitle(video.bvid, video.title);
            leftArtist.setText("本地音乐");
        } else {
            loadAndSetCover(video.bvid);
            applyLeftTitle(video.bvid, video.title);
            leftArtist.setText(video.upName == null || video.upName.isBlank() ? "未知歌手" : video.upName);
        }
        leftTime.setText("0:00 / " + video.durationStr());
        loadLyricForCurrent();   // 必须在 setText 之后
        progressSlider.setMax(1);
        progressSlider.setValue(0);
        lastKnownTotal = 0; // ★ 重置
        setPlayIcon(true);

        pauseOnReady = false; // 用户主动播放，取消"就绪即暂停"
        if (video.isLocal()) {
            audioPlayer.playLocalFile(video.localFile, video.bvid);
        } else {
            audioPlayer.playBvid(video.bvid);
        }
        if (playNavButton != null) playNavButton.getToggle().setSelected(true);
        rememberPlayback(video.bvid);

        refreshRightPlaylistSelection();
        scrollPlaylistToCurrent();
    }

    private HBox createBiliListRow(FavVideo video) {
        HBox row = new HBox(8);
        row.setPadding(new Insets(6, 10, 6, 6));
        row.setAlignment(Pos.CENTER_LEFT);
        row.setStyle("-fx-background-color:transparent;");

        Region leftBar = new Region();
        leftBar.setPrefSize(3, 28);
        leftBar.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:2;");
        leftBar.setVisible(false);
        leftBar.setMouseTransparent(true);
        HBox.setMargin(leftBar, new Insets(0, 6, 0, 0));

        Label title = new Label(resolveTitle(video.bvid, video.title));
        title.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;");
        HBox.setHgrow(title, Priority.ALWAYS);
        row.getChildren().addAll(leftBar, title);

        StackPane cell = new StackPane(row);
        cell.setPadding(new Insets(0));
        StackPane.setAlignment(row, Pos.CENTER_LEFT);

        StackPane hoverFrame = new StackPane();
        hoverFrame.setMinSize(0, 0);
        hoverFrame.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        hoverFrame.setBackground(new Background(
                new BackgroundFill(Color.web(C_PRIMARY, 0.10), new CornerRadii(6), Insets.EMPTY)
        ));
        hoverFrame.setBorder(new Border(
                new BorderStroke(Color.web(C_PRIMARY, 0.40), BorderStrokeStyle.SOLID, new CornerRadii(6), new BorderWidths(1))
        ));
        hoverFrame.setOpacity(0);
        hoverFrame.setTranslateX(4);
        hoverFrame.setTranslateY(4);
        hoverFrame.setMouseTransparent(true);
        cell.getChildren().add(hoverFrame);

        HBox wrapper = new HBox(cell);
        HBox.setHgrow(cell, Priority.ALWAYS);
        wrapper.setAlignment(Pos.CENTER_LEFT);
        wrapper.setStyle("-fx-background-color:transparent;-fx-cursor:hand;");

        wrapper.getProperties().put("leftBar", leftBar);
        wrapper.getProperties().put("bvid", video.bvid);
        wrapper.getProperties().put("titleLabel", title);

        updateRowSelection(wrapper, video.bvid.equals(currentBvid));

        wrapper.setOnMouseEntered(e -> {
            // 快速划过时先停掉上一段，避免两条动画同帧抢 opacity 造成闪烁
            if (wrapper.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
            Timeline in = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(hoverFrame.opacityProperty(), hoverFrame.getOpacity()),
                            new KeyValue(hoverFrame.translateXProperty(), hoverFrame.getTranslateX()),
                            new KeyValue(hoverFrame.translateYProperty(), hoverFrame.getTranslateY())),
                    new KeyFrame(Duration.millis(150),
                            new KeyValue(hoverFrame.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateXProperty(), 0.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateYProperty(), 0.0, Interpolator.EASE_OUT))
            );
            wrapper.getProperties().put("hoverTL", in);
            in.play();
        });

        wrapper.setOnMouseExited(e -> {
            if (wrapper.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
            Timeline out = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(hoverFrame.opacityProperty(), hoverFrame.getOpacity()),
                            new KeyValue(hoverFrame.translateXProperty(), hoverFrame.getTranslateX()),
                            new KeyValue(hoverFrame.translateYProperty(), hoverFrame.getTranslateY())),
                    new KeyFrame(Duration.millis(220),
                            new KeyValue(hoverFrame.opacityProperty(), 0.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateXProperty(), 4.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateYProperty(), 4.0, Interpolator.EASE_OUT))
            );
            wrapper.getProperties().put("hoverTL", out);
            out.setOnFinished(ev -> hoverFrame.setOpacity(0));
            out.play();
        });

        wrapper.setOnMouseClicked(e -> {
            System.out.println("[playlist] 选择视频: " + video.title + " (" + video.bvid + ")");
            startPlaybackFromRow(video, null);

            wrapper.setOpacity(0.72);
            Timeline tl = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(wrapper.opacityProperty(), 0.72)),
                    new KeyFrame(Duration.millis(280), new KeyValue(wrapper.opacityProperty(), 1.0, Interpolator.EASE_OUT))
            );
            tl.play();
        });

        return wrapper;
    }

    @SuppressWarnings("unchecked")
    private void refreshRightPlaylistSelection() {
        if (listContainer == null) return;
        for (var node : listContainer.getChildren()) {
            if (node instanceof HBox row) {
                Object bar = row.getProperties().get("leftBar");
                Object bvid = row.getProperties().get("bvid");
                boolean match = currentBvid != null && currentBvid.equals(bvid);
                if (bar instanceof Region leftBar) {
                    leftBar.setVisible(match);
                    leftBar.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:2;");
                }
                // 圆角 6 与外框 hoverFrame 的 CornerRadii(6) 保持一致
                row.setStyle("-fx-background-color:" + (match ? rgba(C_PRIMARY, 0.10) : "transparent")
                        + ";-fx-background-radius:6;-fx-cursor:hand;");
            }
        }
    }

    private void updateRowSelection(HBox wrapper, boolean selected) {
        Object bar = wrapper.getProperties().get("leftBar");
        if (bar instanceof Region leftBar) {
            leftBar.setVisible(selected);
            leftBar.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:2;");
        }
        // 圆角 6 与外框 hoverFrame 的 CornerRadii(6) 保持一致
        wrapper.setStyle("-fx-background-color:" + (selected ? rgba(C_PRIMARY, 0.10) : "transparent")
                + ";-fx-background-radius:6;-fx-cursor:hand;");
    }

    private void togglePlay() {
        // 注意：不能直接依赖 PlayCallback 的 onPaused/onResumed 来同步歌词。
        // BiliAudioPlayer 里只有 togglePause() 会触发这两个回调，
        // 而这里调的是 pause()/resume()（它们只操作 mediaPlayer、不触发任何回调），
        // 所以那两个回调实际上永远不会被调用。歌词的启停必须在这里显式控制。
        if (audioPlayer.isPlaying()) {
            audioPlayer.pause();
            setPlayIcon(false);
            if (lyricView != null) lyricView.pause();
        } else {
            if (audioPlayer.getCurrentBvid() != null) {
                audioPlayer.resume();
                setPlayIcon(true);
                if (lyricView != null) lyricView.start();
            }
        }
    }

    private void setPlayIcon(boolean playing) {
        String target = playing ? "⏸" : "▶";
        if (target.equals(leftPlayBtn.getText())) return;
        leftPlayBtn.setText(target);
        leftPlayBtn.setScaleX(0.97);
        leftPlayBtn.setScaleY(0.97);
        leftPlayBtn.setOpacity(0.93);
        Timeline tl = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(leftPlayBtn.scaleXProperty(), 0.97, Interpolator.EASE_OUT),
                        new KeyValue(leftPlayBtn.scaleYProperty(), 0.97, Interpolator.EASE_OUT),
                        new KeyValue(leftPlayBtn.opacityProperty(), 0.93, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(200),
                        new KeyValue(leftPlayBtn.scaleXProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(leftPlayBtn.scaleYProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(leftPlayBtn.opacityProperty(), 1.0, Interpolator.EASE_OUT))
        );
        tl.play();
        updateCoverBreath();   // 播放/暂停时同步封面"呼吸"动画
    }

    private String currentBvid = null;

    /** 当前正在播放的歌单队列：开始播放时固定，用户去歌单页切换收藏夹不影响连播/上一首/下一首 */
    private List<FavVideo> playingQueue = null;

    private void bindPlayingQueue(FavVideo video) {
        if (video == null) return;
        // 队列里已经有这首歌 → 保持原队列（连播过程中不要被重建）
        if (playingQueue != null) {
            for (FavVideo fv : playingQueue) {
                if (fv.bvid.equals(video.bvid)) return;
            }
        }
        // 否则找出这首歌所属的收藏夹列表
        for (List<FavVideo> list : folderVideoCache.values()) {
            if (list == null) continue;
            for (FavVideo fv : list) {
                if (fv.bvid.equals(video.bvid)) { playingQueue = list; return; }
            }
        }
        List<FavVideo> cur = getCurrentPlaylist();
        if (cur != null) playingQueue = cur;
    }

    /** 用户点歌开始播放：以当前展示的收藏夹列表作为播放队列（之后切收藏夹不影响连播） */
    private void bindQueueFromView(FavVideo video) {
        List<FavVideo> cur = getCurrentPlaylist();
        if (cur != null) {
            for (FavVideo fv : cur) {
                if (fv.bvid.equals(video.bvid)) { playingQueue = cur; return; }
            }
        }
        playingQueue = null;
        bindPlayingQueue(video);
    }

    /** 连播/切歌用的队列：优先用播放开始时固定的队列 */
    private List<FavVideo> getPlayingQueue() {
        if (playingQueue != null && currentBvid != null) {
            for (FavVideo fv : playingQueue) {
                if (fv.bvid.equals(currentBvid)) return playingQueue;
            }
        }
        return getCurrentPlaylist();
    }

    private void playCurrentBvid(FavVideo video) {
        if (video == null || audioPlayer == null) return;
        bindPlayingQueue(video);
        playTrack(video);
    }

    private List<FavVideo> getCurrentPlaylist() {
        // 本地歌单：正在播放本地歌时，队列就是它（B 站收藏夹缓存可能还停在别的内容上）
        if (localPlayingSongs != null && currentBvid != null && currentBvid.startsWith("local:")) {
            for (FavVideo fv : localPlayingSongs) {
                if (fv.bvid.equals(currentBvid)) return localPlayingSongs;
            }
        }
        if (lastSelectedFolder != null) {
            List<FavVideo> v = folderVideoCache.get(lastSelectedFolder);
            if (v != null && !v.isEmpty()) return v;
        }
        if (currentBvid != null) {
            for (List<FavVideo> v : folderVideoCache.values()) {
                if (v != null) {
                    for (FavVideo fv : v) {
                        if (fv.bvid.equals(currentBvid)) return v;
                    }
                }
            }
        }
        return (syncedVideos != null && !syncedVideos.isEmpty()) ? syncedVideos : null;
    }

    private void prevSong() {
        List<FavVideo> videos = getPlayingQueue();
        if (videos != null) {
            int idx = 0;
            for (int i = 0; i < videos.size(); i++) {
                if (videos.get(i).bvid.equals(currentBvid)) { idx = i; break; }
            }
            idx = (idx - 1 + videos.size()) % videos.size();
            playCurrentBvid(videos.get(idx));
            return;
        }
        currentIndex = (currentIndex - 1 + SONGS.length) % SONGS.length;
        syncLeftPlayerFromState();
    }

    /** 预取下一首（随机模式下再额外备一首随机候选），让切歌几乎无加载延迟，性能友好 */
    private void prefetchNext() {
        if (audioPlayer == null) return;
        List<FavVideo> videos = getPlayingQueue();
        if (videos == null || videos.isEmpty()) return;
        int idx = -1;
        for (int i = 0; i < videos.size(); i++) {
            if (videos.get(i).bvid.equals(currentBvid)) { idx = i; break; }
        }
        if (idx < 0) return;
        int next = (idx + 1) % videos.size();
        if (!videos.get(next).isLocal()) audioPlayer.prefetchBvid(videos.get(next).bvid);
        // 随机模式：多备一首随机候选，提高命中率（仅多一首，占用可控）
        if ("随机播放".equals(loopMode) && videos.size() > 1) {
            int r; do { r = (int) (Math.random() * videos.size()); } while (r == idx);
            if (!videos.get(r).isLocal()) audioPlayer.prefetchBvid(videos.get(r).bvid);
        }
    }

    private void nextSong() {
        List<FavVideo> videos = getPlayingQueue();
        if (videos != null) {
            int idx = 0;
            for (int i = 0; i < videos.size(); i++) {
                if (videos.get(i).bvid.equals(currentBvid)) { idx = i; break; }
            }
            idx = (idx + 1) % videos.size();
            playCurrentBvid(videos.get(idx));
            return;
        }
        currentIndex = (currentIndex + 1) % SONGS.length;
        syncLeftPlayerFromState();
    }

    // ==================== 播放设置：循环模式 ====================

    /** 一首播完后的处理（由 onStopped 在"自然播完"时调用） */
    private void handlePlaybackFinished() {
        // 单曲循环：重播当前这首（本地歌曲也要走本地播放）
        if ("单曲循环".equals(loopMode)) {
            if (audioPlayer != null && currentFavVideo != null) {
                playCurrentBvid(currentFavVideo);
                return;
            }
        }

        List<FavVideo> videos = getPlayingQueue();
        if (videos == null || videos.isEmpty()) {
            setPlayIcon(false);
            return;
        }

        int cur = -1;
        for (int i = 0; i < videos.size(); i++) {
            if (videos.get(i).bvid.equals(currentBvid)) { cur = i; break; }
        }

        int next;
        if ("随机播放".equals(loopMode)) {
            if (videos.size() == 1) {
                next = 0;
            } else {
                // 随机且不连续重复同一首
                do { next = (int) (Math.random() * videos.size()); } while (next == cur);
            }
        } else {
            // 列表循环（默认）：播到末尾回到第一首
            next = cur < 0 ? 0 : (cur + 1) % videos.size();
        }
        playCurrentBvid(videos.get(next));
    }

    // ==================== 歌单页 ====================
    // ==================== 歌单页：左侧三块导航 + 右侧内容区 ====================
    private HBox createFavPage() {
        HBox root = new HBox();

        VBox sidebar = favSidebarRef = createFavSidebar();
        sidebar.setMinWidth(180);
        sidebar.setMaxWidth(220);
        HBox.setHgrow(sidebar, Priority.NEVER);

        favContentArea = new StackPane();
        HBox.setHgrow(favContentArea, Priority.ALWAYS);
        // 透明：白底由底层 centerWhiteBg 提供（受白色底不透明度设置控制）
        favContentArea.setStyle("-fx-background-color:transparent;");
        // 启动时若恢复了上次播放的收藏夹，直接落到它所在的 tab，
        // 否则停在 tab 0 会用 tab 0 的第一个收藏夹把恢复结果覆盖掉
        int initialTab = 0;
        if (lastFavTab == 3) initialTab = 3;                       // 上次停在本地歌单
        else if (lastSelectedFolder != null && lastFavTab == 1) initialTab = 1;
        switchFavTab(initialTab);

        root.getChildren().addAll(sidebar, favContentArea);
        return root;
    }

    private VBox createFavSidebar() {
        favNavCells.clear();

        VBox sidebar = new VBox(4);
        // 透明：左侧淡蓝由常驻 bgBlue 层提供（切到歌单页时停在此处）
        sidebar.setStyle("-fx-background-color:transparent;");
        sidebar.setPadding(new Insets(16, 8, 16, 12));

        String[] categories = {"创建的收藏夹", "我追的合集", "追番与追剧", "本地歌单"};
        for (int i = 0; i < categories.length; i++) {
            sidebar.getChildren().add(createFavNavItem(categories[i], i));
        }

        Region flex = new Region();
        VBox.setVgrow(flex, Priority.ALWAYS);
        sidebar.getChildren().add(flex);

        return sidebar;
    }

    private StackPane createFavNavItem(String text, int index) {
        Label label = new Label(text);
        label.setFont(Font.font(Font.getDefault().getFamily(), index == 0 ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
        // 内联样式固定文字色，优先级高于任何 CSS，避免被意外覆盖成白色
        label.setStyle("-fx-text-fill:" + (index == 0 ? theme("selectedText") : C_TEXT) + ";");
        HBox.setHgrow(label, Priority.ALWAYS);

        Region leftBar = new Region();
        leftBar.setPrefSize(5, 6);           // 宽 5px、高 6px，圆角取半宽(2.5)即胶囊形
        leftBar.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:2.5;");
        leftBar.setOpacity(index == 0 ? 1 : 0);
        // 收起态保留 0.35 的高度而非 0：scaleY 以中心为轴，从中心横向展开比从一条线撑开自然
        leftBar.setScaleY(index == 0 ? 1 : 0.35);
        leftBar.setMouseTransparent(true);
        // 左边距压到 0，让加粗的竖条紧贴后面淡蓝背景的左边缘
        HBox.setMargin(leftBar, new Insets(0, 10, 0, 0));

        HBox row = new HBox(leftBar, label);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPrefHeight(36);
        row.setMaxHeight(36);
        row.setPadding(new Insets(0, 10, 0, 0));

        // 选中态的淡蓝背景：单独一层，用 opacity 做淡入淡出（原先是 setStyle 硬切，无法过渡）
        // 底色改成「主题色轻染」：原来的 selectedBg 与侧栏淡蓝(rightBg)几乎同色，选中项看不出背景
        Region activeBg = new Region();
        activeBg.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.16) + ";-fx-background-radius:8;");
        activeBg.setOpacity(index == 0 ? 1 : 0);
        activeBg.setMouseTransparent(true);

        Region hoverBg = new Region();
        hoverBg.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:8;");
        hoverBg.setOpacity(0);
        hoverBg.setMouseTransparent(true);

        StackPane cell = new StackPane(activeBg, hoverBg, row);
        cell.setCursor(Cursor.HAND);
        cell.getProperties().put("leftBar", leftBar);
        cell.getProperties().put("label", label);
        cell.getProperties().put("hoverBg", hoverBg);
        cell.getProperties().put("activeBg", activeBg);
        favNavCells.add(cell);

        cell.setOnMouseEntered(e -> {
            if (currentFavTab != index) {
                if (cell.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
                Timeline in = new Timeline(
                        new KeyFrame(Duration.ZERO, new KeyValue(hoverBg.opacityProperty(), hoverBg.getOpacity())),
                        new KeyFrame(Duration.millis(170), new KeyValue(hoverBg.opacityProperty(), 0.10, Interpolator.EASE_OUT)));
                cell.getProperties().put("hoverTL", in);
                in.play();
            }
        });
        cell.setOnMouseExited(e -> {
            if (currentFavTab != index) {
                if (cell.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
                Timeline out = new Timeline(
                        new KeyFrame(Duration.ZERO, new KeyValue(hoverBg.opacityProperty(), hoverBg.getOpacity())),
                        new KeyFrame(Duration.millis(240), new KeyValue(hoverBg.opacityProperty(), 0.0, Interpolator.EASE_OUT)));
                cell.getProperties().put("hoverTL", out);
                out.play();
            }
        });
        cell.setOnMouseClicked(e -> switchFavTab(index));

        // 不做入场滑入/逐个淡入：歌单页每次进入都会重建侧栏，
        // 动画重播会让整条选项栏（含背景块）又"动"一次，这里保持静态呈现。
        return cell;
    }

    private void applyFavNavStyle(int index, boolean active) {
        StackPane cell = favNavCells.get(index);
        Region leftBar = (Region) cell.getProperties().get("leftBar");
        Label label = (Label) cell.getProperties().get("label");
        Region hoverBg = (Region) cell.getProperties().get("hoverBg");
        Region activeBg = (Region) cell.getProperties().get("activeBg");

        // 停掉上一次未播完的切换动画：快速连点时两条 Timeline 会同时写同一批属性，导致竖条抖动
        if (cell.getProperties().get("navAnim") instanceof Timeline running) running.stop();

        // 淡蓝背景淡入淡出 + 竖条从中心展开/收起：底色先到位，竖条稍慢一拍展开，层次更柔和
        Timeline anim = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(activeBg.opacityProperty(), activeBg.getOpacity()),
                        new KeyValue(leftBar.opacityProperty(), leftBar.getOpacity()),
                        new KeyValue(leftBar.scaleYProperty(), leftBar.getScaleY())),
                new KeyFrame(Duration.millis(200),
                        new KeyValue(activeBg.opacityProperty(), active ? 1.0 : 0.0, Interpolator.EASE_OUT),
                        new KeyValue(leftBar.opacityProperty(), active ? 1.0 : 0.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(300),
                        new KeyValue(leftBar.scaleYProperty(), active ? 1.0 : 0.35, Interpolator.EASE_BOTH)));
        cell.getProperties().put("navAnim", anim);
        anim.play();

        // 选中态：深蓝粗体文字 + 淡蓝底 + 左竖条区分；未选中深灰；清晰可读，不用白色
        label.setStyle("-fx-text-fill:" + (active ? theme("selectedText") : C_TEXT) + ";");
        label.setFont(Font.font(Font.getDefault().getFamily(), active ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
        if (!active) hoverBg.setOpacity(0);
    }

    private void switchFavTab(int index) {
        currentFavTab = index;
        favTabVisited = true;
        for (int i = 0; i < favNavCells.size(); i++) {
            applyFavNavStyle(i, i == index);
        }
        // 面板立即构造（内部的收藏夹列表是异步拉的，早建早开始），再走淡出 → 淡入
        Node panel = switch (index) {
            case 0 -> createFavListPanel(false);
            case 1 -> createFavListPanel(true);
            case 2 -> createBangumiPanel();
            case 3 -> createLocalPlaylistPanel();
            default -> createPlaceholder("未知分类");
        };

        // 记录批次号：连点 tab 时旧的淡出回调还在排队，靠它避免旧回调把已过期的 panel 塞回容器
        final int switchToken = ++favSwitchToken;

        if (favContentArea.getChildren().isEmpty()) {
            panel.setOpacity(0);
            panel.setScaleX(0.975);
            panel.setScaleY(0.975);
            favContentArea.getChildren().setAll(panel);
            playFavPanelIn(panel);
            return;
        }

        Node old = favContentArea.getChildren().get(0);
        Timeline out = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(old.opacityProperty(), old.getOpacity()),
                        new KeyValue(old.scaleXProperty(), old.getScaleX()),
                        new KeyValue(old.scaleYProperty(), old.getScaleY())),
                new KeyFrame(Duration.millis(140),
                        new KeyValue(old.opacityProperty(), 0, Interpolator.EASE_OUT),
                        new KeyValue(old.scaleXProperty(), 0.975, Interpolator.EASE_OUT),
                        new KeyValue(old.scaleYProperty(), 0.975, Interpolator.EASE_OUT)));
        out.setOnFinished(e -> {
            if (switchToken != favSwitchToken) return;
            panel.setOpacity(0);
            panel.setScaleX(0.975);
            panel.setScaleY(0.975);
            favContentArea.getChildren().setAll(panel);
            playFavPanelIn(panel);
        });
        out.play();
    }

    private void playFavPanelIn(Node panel) {
        // 载入慢一点：淡入 / 上浮 / 放大分开收尾，面板像"缓缓铺开"，不再 180ms 一下子弹出来
        panel.setTranslateY(12);
        Timeline in = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(panel.opacityProperty(), 0, Interpolator.EASE_OUT),
                        new KeyValue(panel.scaleXProperty(), 0.975, Interpolator.EASE_BOTH),
                        new KeyValue(panel.scaleYProperty(), 0.975, Interpolator.EASE_BOTH),
                        new KeyValue(panel.translateYProperty(), 12, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(300),
                        new KeyValue(panel.opacityProperty(), 1.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(400),
                        new KeyValue(panel.translateYProperty(), 0.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(520),
                        new KeyValue(panel.scaleXProperty(), 1.0, Interpolator.EASE_BOTH),
                        new KeyValue(panel.scaleYProperty(), 1.0, Interpolator.EASE_BOTH)));
        in.setOnFinished(e -> panel.setTranslateY(0));
        in.play();
    }

    // 收藏夹面板（collected=false 创建的收藏夹 / true 追更合集）
    private BorderPane createFavListPanel(boolean collected) {
        // 捕获本面板所属的 tab：异步回调里读 currentFavTab 会拿到用户后来切换的值，必须用快照
        final int tabIndex = currentFavTab;

        BorderPane page = new BorderPane();
        // 透明：白底统一由底层 centerWhiteBg 提供（受白色底不透明度设置控制），
        // 不要在此画不透明白底，否则右侧白色背景不会跟着透明
        page.setStyle("-fx-background-color:transparent;");

        ComboBox<FavFolder> folderCombo = new ComboBox<>();
        folderCombo.setPromptText(collected ? "选择追更合集..." : "选择收藏夹...");
        folderCombo.setPrefHeight(30);
        folderCombo.setMaxWidth(Double.MAX_VALUE);
        folderCombo.getStyleClass().add("pcl-combo");

        folderCombo.setCellFactory(cb -> new SmoothFavListCell());
        folderCombo.setButtonCell(new SmoothFavListCell());

        bindPopupFade(folderCombo);
        bindComboHoverScale(folderCombo);

        VBox videoListContainer = new VBox(4);
        videoListContainer.setAlignment(Pos.TOP_CENTER);

        ScrollPane scroll = new ScrollPane(videoListContainer);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-border-color:transparent;");
        // 下沿不留白：列表内容一直延申到卡片边缘（上/左/右仍留 10px 内边距）
        scroll.setPadding(new Insets(10, 10, 0, 10));
        attachSmoothVerticalScroll(scroll);
        StackPane videoListWrap = wrapWithEdgeFade(scroll, theme("panel"));   // 视频列表上下边缘渐隐
        attachBackToTop(videoListWrap, scroll);
        VBox.setVgrow(videoListWrap, Priority.ALWAYS);

        VBox card = new VBox(10);
        card.setPadding(new Insets(12));
        card.setStyle("-fx-background-color:-card-bg;-fx-background-radius:8;-fx-border-color:" + C_BORDER + ";-fx-border-width:1;-fx-border-radius:8;");
        card.setAlignment(Pos.TOP_CENTER);
        card.getChildren().addAll(folderCombo, videoListWrap);
        VBox.setVgrow(card, Priority.ALWAYS);
        page.setCenter(card);
        page.setPadding(new Insets(12));

        // 设置页同款卡片阴影：平时微弱灰影，悬停变蓝
        DropShadow cardShadow = new DropShadow();
        cardShadow.setRadius(8);
        cardShadow.setSpread(0);
        cardShadow.setColor(Color.rgb(0, 0, 0, 0.04));
        cardShadow.setOffsetY(2);
        card.setEffect(cardShadow);

        card.setOnMouseEntered(e -> {
            Timeline in = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(cardShadow.colorProperty(), cardShadow.getColor()),
                            new KeyValue(cardShadow.radiusProperty(), cardShadow.getRadius())),
                    new KeyFrame(Duration.millis(200),
                            new KeyValue(cardShadow.colorProperty(), Color.web(C_PRIMARY, 0.25), Interpolator.EASE_OUT),
                            new KeyValue(cardShadow.radiusProperty(), 14.0, Interpolator.EASE_OUT)));
            in.play();
        });
        card.setOnMouseExited(e -> {
            Timeline out = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(cardShadow.colorProperty(), cardShadow.getColor()),
                            new KeyValue(cardShadow.radiusProperty(), cardShadow.getRadius())),
                    new KeyFrame(Duration.millis(200),
                            new KeyValue(cardShadow.colorProperty(), Color.rgb(0, 0, 0, 0.04), Interpolator.EASE_OUT),
                            new KeyValue(cardShadow.radiusProperty(), 8.0, Interpolator.EASE_OUT)));
            out.play();
        });

        if (biliCookie == null) {
            Label hint = new Label("请先登录 B 站账号");
            hint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:14px;");
            videoListContainer.getChildren().add(hint);
            return page;
        }

        folderCombo.setDisable(true);
        new Thread(() -> {
            long mid = fetchUserMid(biliCookie);
            if (mid == 0) {
                Platform.runLater(() -> folderCombo.setPromptText("获取用户信息失败"));
                return;
            }
            // collected=false → 创建的收藏夹；true → 我追的合集（type=21）
            List<FavFolder> folders = collected
                    ? fetchSeasonFolders(biliCookie, mid)
                    : fetchFavFolders(biliCookie, mid, false);
            Platform.runLater(() -> {
                folderCombo.getItems().addAll(folders);
                if (!folders.isEmpty()) {
                    // 优先落在上次播放的收藏夹上（启动时由 restoreLastFolder 恢复）。
                    // 用 equals 而非只比 id：id 相同但 season 不同是不同类的条目（收藏夹 vs 追更合集）
                    FavFolder toSelect = null;
                    if (lastSelectedFolder != null) {
                        for (FavFolder f : folders) {
                            if (f.equals(lastSelectedFolder)) { toSelect = f; break; }
                        }
                    }
                    if (toSelect == null) toSelect = folders.get(0);
                    lastSelectedFolder = toSelect;
                    lastFavTab = tabIndex;
                    // setValue 会触发 onAction → 先置标志让那次回调跳过，只走这一次显式加载
                    suppressFavAction = true;
                    folderCombo.setValue(toSelect);
                    loadFavVideos(toSelect, videoListContainer, scroll);
                }
                folderCombo.setDisable(false);
            });
        }).start();

        folderCombo.setOnAction(e -> {
            // 程序化 setValue 触发的这次回调：只清标志、不加载（加载已由显式调用完成），避免同一次刷新被加载两次
            if (suppressFavAction) { suppressFavAction = false; return; }
            FavFolder sel = folderCombo.getValue();
            if (sel != null) {
                lastSelectedFolder = sel;
                lastFavTab = tabIndex;
                loadFavVideos(sel, videoListContainer, scroll);
            }
        });

        return page;
    }

    // ==================== 追番与追剧面板 ====================
    private BorderPane createBangumiPanel() {
        BorderPane page = new BorderPane();
        // 透明：白底统一由底层 centerWhiteBg 提供（受白色底不透明度设置控制），
        // 不要在此画不透明白底，否则右侧白色背景不会跟着透明
        page.setStyle("-fx-background-color:transparent;");

        ComboBox<String> filterCombo = new ComboBox<>();
        filterCombo.getItems().addAll("全部", "追番", "追剧");
        filterCombo.setValue("全部");
        filterCombo.setPrefHeight(30);
        filterCombo.setPrefWidth(120);
        filterCombo.getStyleClass().add("pcl-combo");
        bindPopupFade(filterCombo);
        bindComboHoverScale(filterCombo);

        FlowPane cards = new FlowPane(12, 12);
        cards.setAlignment(Pos.TOP_LEFT);
        cards.setPadding(new Insets(4));

        ScrollPane scroll = new ScrollPane(cards);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-border-color:transparent;");
        scroll.setPadding(new Insets(6, 10, 10, 10));
        attachSmoothVerticalScroll(scroll);
        StackPane cardsWrap = wrapWithEdgeFade(scroll, theme("panel"));   // 番剧卡片列表上下边缘渐隐
        attachBackToTop(cardsWrap, scroll);

        HBox top = new HBox(10, filterCombo);
        top.setPadding(new Insets(0, 0, 6, 0));

        VBox body = new VBox(0, top, cardsWrap);
        VBox.setVgrow(cardsWrap, Priority.ALWAYS);
        page.setCenter(body);
        page.setPadding(new Insets(14, 12, 12, 12));

        if (biliCookie == null) {
            Label hint = new Label("请先登录 B 站账号");
            hint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:14px;");
            cards.getChildren().add(hint);
            return page;
        }

        filterCombo.setOnAction(e -> renderBangumiCards(cards, filterCombo.getValue()));

        if (bangumiCache != null) {
            renderBangumiCards(cards, filterCombo.getValue());
        } else {
            Label loading = new Label("加载中...");
            loading.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
            cards.getChildren().add(loading);
            new Thread(() -> {
                long mid = fetchUserMid(biliCookie);
                List<BangumiItem> items = mid == 0 ? new ArrayList<>() : fetchBangumiFollows(biliCookie, mid);
                Platform.runLater(() -> {
                    bangumiCache = items;
                    renderBangumiCards(cards, filterCombo.getValue());
                });
            }).start();
        }
        return page;
    }

    private void renderBangumiCards(FlowPane cards, String filter) {
        cards.getChildren().clear();
        if (bangumiCache == null || bangumiCache.isEmpty()) {
            Label empty = new Label("暂无追番/追剧内容");
            empty.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
            cards.getChildren().add(empty);
            return;
        }
        for (BangumiItem item : bangumiCache) {
            if ("追番".equals(filter) && item.type != 1) continue;
            if ("追剧".equals(filter) && item.type != 2) continue;
            cards.getChildren().add(createBangumiCard(item));
        }
    }

    private VBox createBangumiCard(BangumiItem item) {
        ImageView cover = new ImageView();
        cover.setFitWidth(110);
        cover.setFitHeight(146);
        cover.setPreserveRatio(true);
        try {
            cover.setImage(new Image(item.cover, 110, 146, true, true, true));
        } catch (Exception ignored) { }
        Rectangle clip = new Rectangle(110, 146);
        clip.setArcWidth(10);
        clip.setArcHeight(10);
        cover.setClip(clip);

        Label title = new Label(item.title);
        title.setMaxWidth(110);
        title.setMinHeight(16);
        title.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:12px;");
        title.setEllipsisString("...");

        Label badge = new Label(item.badge == null || item.badge.isEmpty() ? "番剧" : item.badge);
        badge.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;");
        badge.setMaxWidth(110);

        VBox card = new VBox(6, cover, title, badge);
        card.setPrefWidth(110);
        card.setCursor(Cursor.HAND);
        card.setOnMouseClicked(e -> switchToBangumiEps(item));

        card.setOnMouseEntered(e -> {
            Timeline in = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(card.translateYProperty(), card.getTranslateY())),
                    new KeyFrame(Duration.millis(120), new KeyValue(card.translateYProperty(), -3, Interpolator.EASE_OUT)));
            in.play();
        });
        card.setOnMouseExited(e -> {
            Timeline out = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(card.translateYProperty(), card.getTranslateY())),
                    new KeyFrame(Duration.millis(140), new KeyValue(card.translateYProperty(), 0, Interpolator.EASE_OUT)));
            out.play();
        });

        return card;
    }

    private void switchToBangumiEps(BangumiItem item) {
        BorderPane panel = createBangumiEpPanel(item);
        panel.setOpacity(0);
        panel.setScaleX(0.97);
        panel.setScaleY(0.97);
        favContentArea.getChildren().setAll(panel);
        Timeline in = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(panel.opacityProperty(), 0, Interpolator.EASE_OUT),
                        new KeyValue(panel.scaleXProperty(), 0.97, Interpolator.EASE_OUT),
                        new KeyValue(panel.scaleYProperty(), 0.97, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(180),
                        new KeyValue(panel.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(panel.scaleXProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(panel.scaleYProperty(), 1.0, Interpolator.EASE_OUT)));
        in.play();
    }

    private BorderPane createBangumiEpPanel(BangumiItem item) {
        BorderPane page = new BorderPane();
        // 透明：白底统一由底层 centerWhiteBg 提供（受白色底不透明度设置控制），
        // 不要在此画不透明白底，否则右侧白色背景不会跟着透明
        page.setStyle("-fx-background-color:transparent;");

        Label back = new Label("← 返回");
        back.setCursor(Cursor.HAND);
        back.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:13px;-fx-font-weight:bold;");
        back.setOnMouseClicked(e -> switchFavTab(2));

        Label title = new Label(item.title);
        title.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:15px;-fx-font-weight:bold;");
        HBox.setHgrow(title, Priority.ALWAYS);

        HBox top = new HBox(12, back, title);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(2, 0, 10, 2));

        VBox epContainer = new VBox(4);
        epContainer.setAlignment(Pos.TOP_CENTER);

        ScrollPane scroll = new ScrollPane(epContainer);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-border-color:transparent;");
        scroll.setPadding(new Insets(10));
        attachSmoothVerticalScroll(scroll);
        StackPane epWrap = wrapWithEdgeFade(scroll, theme("panel"));   // 剧集列表上下边缘渐隐
        attachBackToTop(epWrap, scroll);

        VBox body = new VBox(0, top, epWrap);
        VBox.setVgrow(epWrap, Priority.ALWAYS);
        page.setCenter(body);
        page.setPadding(new Insets(12));

        if (biliCookie == null) {
            Label hint = new Label("请先登录 B 站账号");
            hint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:14px;");
            epContainer.getChildren().add(hint);
            return page;
        }

        List<FavVideo> cached = seasonEpCache.get(item.seasonId);
        if (cached != null) {
            renderBangumiEps(cached, epContainer);
        } else {
            Label loading = new Label("加载中...");
            loading.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
            epContainer.getChildren().add(loading);
            new Thread(() -> {
                List<FavVideo> eps = fetchSeasonEps(biliCookie, item.seasonId);
                Platform.runLater(() -> {
                    seasonEpCache.put(item.seasonId, eps);
                    renderBangumiEps(eps, epContainer);
                });
            }).start();
        }
        return page;
    }

    private void renderBangumiEps(List<FavVideo> eps, VBox container) {
        container.getChildren().clear();
        if (eps == null || eps.isEmpty()) {
            Label empty = new Label("暂无可用剧集");
            empty.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
            container.getChildren().add(empty);
            return;
        }
        for (int i = 0; i < eps.size(); i++) {
            container.getChildren().add(createFavVideoRow(eps.get(i), i, eps));
        }
    }

    // ==================== 本地歌单（拖入创建 / 只改本地） ====================

    /** 歌单页「本地歌单」面板：下拉选歌单 + 可编辑歌曲列表 */
    private BorderPane createLocalPlaylistPanel() {
        BorderPane page = new BorderPane();
        page.setStyle("-fx-background-color:transparent;");
        page.setPadding(new Insets(12));

        String plainBtnStyle = "-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:6 14;";

        localPlaylistCombo = new ComboBox<>();
        localPlaylistCombo.setPrefHeight(30);
        localPlaylistCombo.setMaxWidth(Double.MAX_VALUE);
        localPlaylistCombo.getStyleClass().add("pcl-combo");
        localPlaylistCombo.setPromptText("选择本地歌单...");
        bindPopupFade(localPlaylistCombo);
        bindComboHoverScale(localPlaylistCombo);
        HBox.setHgrow(localPlaylistCombo, Priority.ALWAYS);

        Button newBtn = new Button("新建");
        Button renameBtn = new Button("重命名");
        Button delBtn = new Button("删除歌单");
        for (Button b : new Button[]{newBtn, renameBtn, delBtn}) {
            b.setStyle(plainBtnStyle);
            attachButtonFx(b);
        }
        HBox top = new HBox(8, localPlaylistCombo, newBtn, renameBtn, delBtn);
        top.setAlignment(Pos.CENTER_LEFT);

        localRowsBox = new VBox(4);
        localRowsBox.setAlignment(Pos.TOP_CENTER);
        ScrollPane scroll = new ScrollPane(localRowsBox);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-border-color:transparent;");
        scroll.setPadding(new Insets(10, 10, 0, 10));
        attachSmoothVerticalScroll(scroll);
        StackPane listWrap = wrapWithEdgeFade(scroll, theme("panel"));
        attachBackToTop(listWrap, scroll);
        VBox.setVgrow(listWrap, Priority.ALWAYS);

        localStatusLabel = new Label();
        localStatusLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
        localStatusLabel.setWrapText(true);

        VBox card = new VBox(8, listWrap, localStatusLabel);
        card.setPadding(new Insets(12));
        card.setStyle("-fx-background-color:-card-bg;-fx-background-radius:8;-fx-border-color:" + C_BORDER
                + ";-fx-border-width:1;-fx-border-radius:8;");
        VBox.setVgrow(card, Priority.ALWAYS);
        DropShadow ds = new DropShadow();
        ds.setRadius(8);
        ds.setSpread(0);
        ds.setColor(Color.rgb(0, 0, 0, 0.04));
        ds.setOffsetY(2);
        card.setEffect(ds);

        VBox body = new VBox(8, top, card);
        VBox.setVgrow(card, Priority.ALWAYS);
        page.setCenter(body);

        localPlaylistCombo.getSelectionModel().selectedItemProperty().addListener((o, ov, nv) -> {
            if (localComboSync || nv == null) return;
            lastLocalPlaylist = nv;
            lastFavTab = 3;
            renderLocalPlaylist();
        });
        newBtn.setOnAction(e -> newLocalPlaylist());
        renameBtn.setOnAction(e -> renameLocalPlaylist());
        delBtn.setOnAction(e -> deleteLocalPlaylist());

        refreshLocalCombo();
        renderLocalPlaylist();
        return page;
    }

    /** 重建本地歌单下拉并选中当前歌单 */
    private void refreshLocalCombo() {
        ComboBox<LocalPlaylist> cb = localPlaylistCombo;
        if (cb == null) return;
        int idx = lastLocalPlaylist == null ? -1 : localPlaylists.indexOf(lastLocalPlaylist);
        localComboSync = true;
        cb.getItems().setAll(localPlaylists);
        if (localPlaylists.isEmpty()) {
            lastLocalPlaylist = null;
            cb.getSelectionModel().clearSelection();
        } else {
            if (idx < 0 || idx >= localPlaylists.size()) idx = 0;
            cb.getSelectionModel().select(idx);
            lastLocalPlaylist = localPlaylists.get(idx);
        }
        localComboSync = false;
    }

    /** 渲染当前本地歌单的歌曲列表 */
    private void renderLocalPlaylist() {
        if (localRowsBox == null) return;
        localRowsBox.getChildren().clear();
        LocalPlaylist pl = lastLocalPlaylist;
        Label hint;
        if (pl == null) {
            hint = new Label(localPlaylists.isEmpty()
                    ? "还没有本地歌单：把音乐文件夹拖进窗口，会自动新建歌单并加入其中的歌曲"
                    : "在上方选择一个歌单");
        } else if (pl.songs.isEmpty()) {
            hint = new Label("「" + pl.name + "」还是空的：把歌曲或文件夹拖进窗口即可加入");
        } else {
            hint = null;
        }
        if (hint != null) {
            hint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
            hint.setWrapText(true);
            hint.setPadding(new Insets(24, 12, 12, 12));
            localRowsBox.getChildren().add(hint);
            return;
        }
        for (int i = 0; i < pl.songs.size(); i++) {
            localRowsBox.getChildren().add(createLocalSongRow(pl, i));
        }
    }

    /** 本地歌单里的一行：序号 + 标题 + 时长 + 上移/下移/移除 */
    private HBox createLocalSongRow(LocalPlaylist pl, int index) {
        FavVideo v = pl.songs.get(index);
        boolean missing = v.localFile == null || !v.localFile.exists();

        Label num = new Label(String.valueOf(index + 1));
        num.setMinWidth(20);
        num.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");

        Label title = new Label(v.title);
        title.setStyle("-fx-text-fill:" + (missing ? C_SUB : C_TEXT) + ";-fx-font-size:13px;");
        title.setMaxWidth(Double.MAX_VALUE);
        title.setEllipsisString("...");
        Label sub = new Label(missing ? "文件不存在" : v.durationStr());
        sub.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        VBox info = new VBox(2, title, sub);
        HBox.setHgrow(info, Priority.ALWAYS);

        String miniStyle = "-fx-background-color:transparent;-fx-text-fill:" + C_SUB
                + ";-fx-font-size:11px;-fx-padding:2 6;-fx-cursor:hand;";
        Button up = new Button("↑");
        Button down = new Button("↓");
        Button remove = new Button("移除");
        for (Button b : new Button[]{up, down, remove}) b.setStyle(miniStyle);
        up.setDisable(index == 0);
        down.setDisable(index >= pl.songs.size() - 1);
        up.setOnAction(e -> moveLocalSong(index, -1));
        down.setOnAction(e -> moveLocalSong(index, 1));
        remove.setOnAction(e -> removeLocalSong(index));

        HBox row = new HBox(8, num, info, up, down, remove);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(6, 10, 6, 10));
        row.setStyle("-fx-background-color:-card-bg;-fx-background-radius:6;-fx-cursor:hand;");
        row.setOnMouseEntered(e -> {
            if (!row.isHover()) return;
            row.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.08) + ";-fx-background-radius:6;-fx-cursor:hand;");
        });
        row.setOnMouseExited(e -> row.setStyle("-fx-background-color:-card-bg;-fx-background-radius:6;-fx-cursor:hand;"));
        row.setOnMouseClicked(e -> {
            if (isButtonEvent(e.getTarget(), row)) return;
            playLocalSong(pl, index);
        });
        return row;
    }

    /** 点击事件是否来自行内按钮（按钮自己处理，别再触发播放） */
    private static boolean isButtonEvent(Object target, Node row) {
        Node n = target instanceof Node ? (Node) target : null;
        while (n != null && n != row) {
            if (n instanceof Button) return true;
            n = n.getParent();
        }
        return false;
    }

    /** 播放本地歌单里的某一首：锁定该歌单为播放队列，并同步播放页右侧列表 */
    private void playLocalSong(LocalPlaylist pl, int index) {
        if (pl == null || index < 0 || index >= pl.songs.size()) return;
        FavVideo v = pl.songs.get(index);
        if (v.localFile == null || !v.localFile.exists()) {
            setLocalStatus("文件不存在：" + (v.localFile == null ? "" : v.localFile.getAbsolutePath()));
            return;
        }
        playingQueue = pl.songs;
        localPlayingSongs = pl.songs;
        syncedVideos = pl.songs;
        syncedFolderTitle = pl.name;
        playTrack(v);
        // 必须等 currentBvid 变成 local: 之后再填右侧列表，否则 getCurrentPlaylist() 还会返回收藏夹
        if (listContainer != null && playlistScroll != null) {
            fillPlaylistInto(listContainer, playlistScroll);
            refreshRightPlaylistSelection();
            scrollPlaylistToCurrent();
        }
        setLocalStatus("正在播放：" + v.title);
        if (mainContentCache == null) mainContentCache = createMainContent();
        switchPage(mainContentCache);
    }

    private void moveLocalSong(int index, int delta) {
        LocalPlaylist pl = lastLocalPlaylist;
        if (pl == null || index < 0 || index >= pl.songs.size()) return;
        int j = index + delta;
        if (j < 0 || j >= pl.songs.size()) return;
        Collections.swap(pl.songs, index, j);
        saveLocalPlaylists();
        renderLocalPlaylist();
        setLocalStatus(delta < 0 ? "已上移" : "已下移");
    }

    private void removeLocalSong(int index) {
        LocalPlaylist pl = lastLocalPlaylist;
        if (pl == null || index < 0 || index >= pl.songs.size()) return;
        String title = pl.songs.remove(index).title;
        saveLocalPlaylists();
        renderLocalPlaylist();
        refreshLocalCombo();   // 下拉里的数量要跟着变
        setLocalStatus("已从歌单移除「" + title + "」（磁盘文件没有删除）");
    }

    private void newLocalPlaylist() {
        String name = askPlaylistName("新建本地歌单", "新歌单");
        if (name == null) return;
        LocalPlaylist pl = new LocalPlaylist(uniqueLocalPlaylistName(name));
        localPlaylists.add(pl);
        lastLocalPlaylist = pl;
        saveLocalPlaylists();
        refreshLocalCombo();
        renderLocalPlaylist();
        setLocalStatus("已新建歌单「" + pl.name + "」，把歌曲拖进窗口即可加入");
    }

    private void renameLocalPlaylist() {
        LocalPlaylist pl = lastLocalPlaylist;
        if (pl == null) {
            setLocalStatus("先选择一个本地歌单");
            return;
        }
        String oldName = pl.name;
        String name = askPlaylistName("重命名歌单", oldName);
        if (name == null || name.equals(oldName)) return;
        pl.name = uniqueLocalPlaylistName(name);
        // 播放页右侧标题跟着改（正在播这个歌单的话）
        if (oldName.equals(syncedFolderTitle)) syncedFolderTitle = pl.name;
        saveLocalPlaylists();
        refreshLocalCombo();
        renderLocalPlaylist();
        setLocalStatus("已重命名为「" + pl.name + "」");
    }

    private void deleteLocalPlaylist() {
        LocalPlaylist pl = lastLocalPlaylist;
        if (pl == null) {
            setLocalStatus("先选择一个本地歌单");
            return;
        }
        ButtonType del = new ButtonType("删除歌单", ButtonBar.ButtonData.OK_DONE);
        Alert a = new Alert(Alert.AlertType.CONFIRMATION,
                "只删除本地的歌单记录，磁盘上的音频文件不会被删除。", del, ButtonType.CANCEL);
        a.initOwner(primaryStage);
        a.setTitle("删除歌单");
        a.setHeaderText("确定删除「" + pl.name + "」？");
        if (a.showAndWait().orElse(ButtonType.CANCEL) != del) return;

        localPlaylists.remove(pl);
        if (playingQueue == pl.songs) playingQueue = null;
        if (localPlayingSongs == pl.songs) localPlayingSongs = null;
        lastLocalPlaylist = localPlaylists.isEmpty() ? null : localPlaylists.get(0);
        saveLocalPlaylists();
        refreshLocalCombo();
        renderLocalPlaylist();
        setLocalStatus("已删除歌单「" + pl.name + "」");
    }

    private String askPlaylistName(String title, String initial) {
        TextInputDialog d = new TextInputDialog(initial == null ? "" : initial);
        d.initOwner(primaryStage);
        d.setTitle(title);
        d.setHeaderText(null);
        d.setContentText("歌单名称：");
        String name = d.showAndWait().map(String::trim).orElse(null);
        if (name == null || name.isEmpty()) return null;
        return name.length() > 40 ? name.substring(0, 40) : name;
    }

    private void setLocalStatus(String text) {
        if (localStatusLabel != null) localStatusLabel.setText(text == null ? "" : text);
    }

    private String uniqueLocalPlaylistName(String base) {
        String b = (base == null || base.isBlank()) ? "本地歌单" : base.trim();
        String name = b;
        int i = 2;
        while (true) {
            boolean used = false;
            for (LocalPlaylist p : localPlaylists) {
                if (p.name.equals(name)) { used = true; break; }
            }
            if (!used) return name;
            name = b + " (" + (i++) + ")";
        }
    }

    // ---------- 本地歌单持久化 ----------

    private void saveLocalPlaylists() {
        try {
            Path p = Paths.get(LOCAL_PLAYLIST_FILE);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            List<String> lines = new ArrayList<>();
            for (LocalPlaylist pl : localPlaylists) {
                lines.add("P\t" + pl.name.replace('\t', ' '));
                for (FavVideo v : pl.songs) {
                    if (v.localFile != null) lines.add("S\t" + v.localFile.getAbsolutePath());
                }
            }
            Files.write(p, lines, StandardCharsets.UTF_8);
        } catch (Exception e) {
            System.out.println("[local] 保存本地歌单失败: " + e.getMessage());
        }
    }

    private void loadLocalPlaylists() {
        localPlaylists.clear();
        try {
            Path p = Paths.get(LOCAL_PLAYLIST_FILE);
            if (!Files.isRegularFile(p)) return;
            LocalPlaylist cur = null;
            for (String line : Files.readAllLines(p, StandardCharsets.UTF_8)) {
                if (line.startsWith("P\t")) {
                    cur = new LocalPlaylist(line.substring(2).trim());
                    localPlaylists.add(cur);
                } else if (line.startsWith("S\t") && cur != null) {
                    String path = line.substring(2).trim();
                    if (!path.isEmpty()) cur.songs.add(FavVideo.local(new File(path)));
                }
            }
            System.out.println("[local] 已加载 " + localPlaylists.size() + " 个本地歌单");
        } catch (Exception e) {
            System.out.println("[local] 读取本地歌单失败: " + e.getMessage());
        }
    }

    /** 按 local: key 在所有本地歌单里找这首歌（启动恢复用） */
    private FavVideo findLocalSong(String key) {
        if (key == null) return null;
        for (LocalPlaylist pl : localPlaylists) {
            for (FavVideo v : pl.songs) {
                if (key.equals(v.bvid)) return v;
            }
        }
        return null;
    }

    private LocalPlaylist localPlaylistOf(FavVideo song) {
        if (song == null) return null;
        for (LocalPlaylist pl : localPlaylists) {
            if (pl.songs.contains(song)) return pl;
        }
        return null;
    }

    // ---------- 拖入文件夹 / 歌曲 ----------

    /**
     * 处理拖入的文件：文件夹各自新建一个本地歌单（递归找音频），
     * 零散歌曲加入当前本地歌单（没有就新建）。只写本地记录，不动 B 站。
     *
     * @return 是否有内容被导入
     */
    private boolean importDroppedFiles(List<File> files) {
        if (files == null || files.isEmpty()) return false;
        List<File> audioFiles = new ArrayList<>();
        List<File> dirs = new ArrayList<>();
        for (File f : files) {
            if (f.isDirectory()) dirs.add(f);
            else if (isAudioFile(f)) audioFiles.add(f);
        }
        if (dirs.isEmpty() && audioFiles.isEmpty()) return false;

        int added = 0;
        LocalPlaylist target = null;
        // 文件夹：一个文件夹 = 一个歌单，名字取文件夹名
        for (File dir : dirs) {
            List<File> found = scanAudioFiles(dir, 0);
            if (found.isEmpty()) continue;
            LocalPlaylist pl = new LocalPlaylist(uniqueLocalPlaylistName(dir.getName()));
            for (File f : found) pl.songs.add(FavVideo.local(f));
            localPlaylists.add(pl);
            target = pl;
            added += found.size();
        }
        // 零散歌曲：加入当前歌单；没有当前歌单就新建一个
        if (!audioFiles.isEmpty()) {
            if (target == null) target = lastLocalPlaylist;
            if (target == null) {
                target = new LocalPlaylist(uniqueLocalPlaylistName("导入的歌单"));
                localPlaylists.add(target);
            }
            added += addSongsToLocalPlaylist(target, audioFiles);
        }
        if (target == null || added == 0) {
            setLocalStatus("没有找到可导入的音频文件");
            return false;
        }
        saveLocalPlaylists();
        lastLocalPlaylist = target;
        showLocalAfterDrop();
        setLocalStatus("已导入 " + added + " 首到「" + target.name + "」");
        return true;
    }

    private int addSongsToLocalPlaylist(LocalPlaylist pl, List<File> files) {
        Set<String> have = new HashSet<>();
        for (FavVideo v : pl.songs) {
            if (v.localFile != null) have.add(v.localFile.getAbsolutePath().toLowerCase(java.util.Locale.ROOT));
        }
        int n = 0;
        for (File f : files) {
            String key = f.getAbsolutePath().toLowerCase(java.util.Locale.ROOT);
            if (!have.add(key)) continue;   // 同一文件不重复加
            pl.songs.add(FavVideo.local(f));
            n++;
        }
        return n;
    }

    /** 拖入完成后把界面切到本地歌单分类并选中目标歌单 */
    private void showLocalAfterDrop() {
        lastFavTab = 3;
        if (favContentArea != null && favContentArea.getScene() != null) {
            if (currentFavTab == 3) {
                refreshLocalCombo();
                renderLocalPlaylist();
            } else {
                switchFavTab(3);
            }
            return;
        }
        if (navButtons.size() > 1) navButtons.get(1).getToggle().setSelected(true);
    }

    private static boolean hasImportableAudio(List<File> files) {
        if (files == null) return false;
        for (File f : files) {
            if (f.isDirectory() || isAudioFile(f)) return true;
        }
        return false;
    }

    private static boolean isAudioFile(File f) {
        if (f == null || !f.isFile()) return false;
        String n = f.getName().toLowerCase(java.util.Locale.ROOT);
        return n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".flac") || n.endsWith(".m4a")
                || n.endsWith(".aac") || n.endsWith(".ogg") || n.endsWith(".opus")
                || n.endsWith(".wma") || n.endsWith(".aiff") || n.endsWith(".aif") || n.endsWith(".ape");
    }

    /** 递归扫描文件夹里的音频（最多 3 层，按文件名排序，避免专辑目录顺序乱） */
    private List<File> scanAudioFiles(File dir, int depth) {
        List<File> out = new ArrayList<>();
        File[] fs = dir.listFiles();
        if (fs == null) return out;
        Arrays.sort(fs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : fs) {
            if (f.isDirectory()) {
                if (depth < 3) out.addAll(scanAudioFiles(f, depth + 1));
            } else if (isAudioFile(f)) {
                out.add(f);
            }
        }
        return out;
    }

    /** 拖入音频时的全窗提示层 */
    private StackPane buildDropOverlay() {
        Region dim = new Region();
        dim.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.14)
                + ";-fx-background-radius:" + windowCornerRadius + ";");
        Label t1 = new Label("松开鼠标导入本地");
        t1.setStyle("-fx-text-fill:white;-fx-font-size:16px;-fx-font-weight:bold;");
        Label t2 = new Label("文件夹 → 自动新建本地歌单　·　歌曲 → 加入当前歌单（只改本地）");
        t2.setStyle("-fx-text-fill:white;-fx-font-size:12px;");
        VBox card = new VBox(6, t1, t2);
        card.setAlignment(Pos.CENTER);
        card.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
        card.setPadding(new Insets(18, 26, 18, 26));
        card.setStyle("-fx-background-color:" + rgba(C_TEXT, 0.84) + ";-fx-background-radius:12;");
        StackPane overlay = new StackPane(dim, card);
        overlay.setVisible(false);
        overlay.setMouseTransparent(true);
        overlay.setPickOnBounds(false);
        return overlay;
    }

    private void showDropOverlay(boolean show) {
        if (dropOverlay == null) return;
        dropOverlay.setVisible(show);
        dropOverlay.setOpacity(show ? 1 : 0);
    }

    private void handleAudioDragOver(DragEvent e) {
        if (!e.getDragboard().hasFiles() || !hasImportableAudio(e.getDragboard().getFiles())) return;
        e.acceptTransferModes(TransferMode.COPY);
        showDropOverlay(true);
        e.consume();
    }

    private void handleAudioDrop(DragEvent e) {
        showDropOverlay(false);
        Dragboard db = e.getDragboard();
        // 字体等其它文件不动它（设置页有各自的拖放处理）
        if (!db.hasFiles() || !hasImportableAudio(db.getFiles())) return;
        boolean ok = importDroppedFiles(db.getFiles());
        e.setDropCompleted(ok);
        e.consume();
    }

    /**
     * 用完整列表渲染歌单页（缓存命中等已经拿到全量数据的场景）：
     * 先出第一页，其余滚到底再补。
     */
    private void renderFavVideos(FavFolder folder, List<FavVideo> videos, VBox container, ScrollPane scroll, String folderTitle) {
        beginFavRender(folder, videos, container, scroll, folderTitle);
        if (videos.isEmpty()) {
            setFavStatus("收藏夹为空");
            return;
        }
        setFavStatus(null);
        setupFavLazyRender(scroll);
    }

    /**
     * 开始一轮歌单页渲染：清空容器、作废进行中的异步加载、重置渲染水位、同步到播放页。
     */
    private void beginFavRender(FavFolder folder, List<FavVideo> videos, VBox container, ScrollPane scroll, String folderTitle) {
        favRenderToken++;           // 作废上一批尚未回调完的异步加载
        favStreaming = false;
        favRenderData = videos;
        loadedVideoCount = 0;       // 渲染水位归零：一个 row 都还没建

        // ScrollPane 与 rowsBox 都是复用的：必须先摘掉旧监听再换新容器，
        // 否则旧监听还引用着上一个收藏夹的数据源，会把别的数据追加进当前列表
        if (favScrollListener != null) {
            scroll.vvalueProperty().removeListener(favScrollListener);
            favScrollListener = null;
        }
        if (favFillListener != null && favRowsBox != null) {
            favRowsBox.heightProperty().removeListener(favFillListener);
            favFillListener = null;
        }

        container.getChildren().clear();
        // 换了收藏夹就该从头看，否则会停在上一收藏夹的滚动位置
        scroll.setVvalue(0);

        favRowsBox = new VBox(4);
        favRowsBox.setAlignment(Pos.TOP_CENTER);
        favStatusLabel = new Label();
        favStatusLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:13px;");
        favStatusLabel.setMouseTransparent(true);
        favStatusLabel.setVisible(false);
        favStatusLabel.setManaged(false);   // 隐藏时不占位，避免空态时列表中间留一道空隙
        container.getChildren().addAll(favRowsBox, favStatusLabel);

        if (folder != null && folder.equals(lastSelectedFolder)) {
            syncedVideos = videos;
            syncedFolderTitle = folderTitle;
            // 播放页右侧的列表要跟着换：它只在启动恢复时重建过一次，
            // 不在这里重建的话，用户在歌单页换了收藏夹后回播放页看到的仍是旧内容
            // （甚至一直停在"请先在「歌单」页选择收藏夹"）。
            if (listContainer != null && playlistScroll != null) {
                fillPlaylistInto(listContainer, playlistScroll);
            }
        }
        if (folder != null) folderVideoCache.put(folder, videos);
    }

    /** 设置尾部状态行文案；传 null 则隐藏 */
    private void setFavStatus(String text) {
        if (favStatusLabel == null) return;
        if (text == null) {
            favStatusLabel.setVisible(false);
            favStatusLabel.setManaged(false);
            return;
        }
        favStatusLabel.setText(text);
        favStatusLabel.setVisible(true);
        favStatusLabel.setManaged(true);
    }

    /**
     * 把已渲染行数推进到 target（不超过数据源长度），幂等：已渲染的不会重复创建。
     *
     * <p>这是唯一的建行入口。收藏夹动辄上千条，绝不能把拉到的数据全渲染成节点，
     * 只维护"渲染水位"，视口里看多少建多少。
     */
    private void ensureFavRowsRendered(int target) {
        List<FavVideo> data = favRenderData;
        if (data == null || favRowsBox == null) return;
        int end = Math.min(target, data.size());
        int order = 0;
        for (int i = loadedVideoCount; i < end; i++) {
            Node row = createFavVideoRow(data.get(i), i, data);
            favRowsBox.getChildren().add(row);
            animateNodeIn(row, order++);
        }
        if (end > loadedVideoCount) loadedVideoCount = end;
    }

    /**
     * 节点入场：淡入 + 轻微上移归位。
     *
     * <p>orderInBatch 是本批次内的序号（不是全局行号），所以无论是渐进加载到的每一页、
     * 还是滚到底补的一批，动画都从头错落，不会出现"最后几行等半天才出现"。
     * 延迟封顶 260ms，配合 360ms 时长；整体节奏放慢，行像"浮上来"而不是一下冒出来。
     */
    private void animateNodeIn(Node node, int orderInBatch) {
        node.setOpacity(0);
        node.setTranslateY(14);
        Timeline tl = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(node.opacityProperty(), 0),
                        new KeyValue(node.translateYProperty(), 14)),
                new KeyFrame(Duration.millis(240),
                        new KeyValue(node.opacityProperty(), 1.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(360),
                        new KeyValue(node.translateYProperty(), 0.0, Interpolator.EASE_BOTH)));
        tl.setDelay(Duration.millis(Math.min(orderInBatch * 26.0, 260.0)));
        tl.play();
    }

    /**
     * 装配懒渲染：先出首屏，再挂两个触发源。
     *
     * <p>滚到底只是触发源之一。内容填不满视口时根本没有滚动条，光靠滚动事件会卡在首屏，
     * 所以再监听视口高度变化，只要内容还矮于视口就继续补批。
     *
     * <p>渐近加载期间同样挂这些监听：数据还在增长不影响"水位按需推进"这套逻辑，
     * 滚到底时水位够就显示、不够就说明新数据还没到。
     */
    private void setupFavLazyRender(ScrollPane scroll) {
        if (favRenderData == null || favRenderData.isEmpty()) return;
        ensureFavRowsRendered(VIDEO_PAGE_SIZE);
        bindFavLazyRender(scroll);
    }

    /**
     * 只绑懒渲染监听，不碰首屏渲染。
     *
     * <p>必须独立出来：渐近加载开始时数据是空的，只能先绑监听，
     * 等每页回调推数据；若和数据是否到达绑在一起，streaming 路径会因为空列表直接 return，
     * 导致全程没有监听、加载完滚到底也补不出新行。
     */
    private void bindFavLazyRender(ScrollPane scroll) {
        if (favScrollListener != null || favFillListener != null) return;  // 幂等

        favScrollListener = (obs, oldVal, newVal) -> {
            List<FavVideo> data = favRenderData;
            if (data == null) return;
            if (newVal.doubleValue() >= 0.95 && loadedVideoCount < data.size()) {
                ensureFavRowsRendered(loadedVideoCount + VIDEO_PAGE_SIZE);
                refreshFavTailHint();
            }
        };
        scroll.vvalueProperty().addListener(favScrollListener);

        // 监听内容高度而非视口高度：补批后变高的是内容，
        // 挂在内容上才能"补一批→变高→再判断"自动收敛，一次补到底
        favFillListener = (obs, oldH, newH) -> {
            List<FavVideo> data = favRenderData;
            if (data == null || favRowsBox == null) return;
            if (loadedVideoCount >= data.size()) return;
            // 内容还矮于视口就继续补
            if (newH.doubleValue() > scroll.getHeight()) return;
            ensureFavRowsRendered(loadedVideoCount + VIDEO_PAGE_SIZE);
            refreshFavTailHint();
        };
        favRowsBox.heightProperty().addListener(favFillListener);
    }

    /**
     * 视口底部已贴近内容底部时主动补一批行。
     *
     * <p>不能只依赖滚动监听：用户停在底部后 vvalue 不再变化，此时即便新数据到达，
     * 监听也不会触发，界面就卡在"滚不动也没新内容"。数据每来一页都要主动查一次。
     */
    private void topUpFavRowsIfNearBottom(ScrollPane scroll) {
        List<FavVideo> data = favRenderData;
        if (data == null || favRowsBox == null) return;
        if (loadedVideoCount >= data.size()) return;
        double contentH = favRowsBox.getHeight();
        double viewH = scroll.getHeight();
        // 内容还没填满视口（撑不出滚动条），直接补
        if (contentH <= viewH) {
            ensureFavRowsRendered(loadedVideoCount + VIDEO_PAGE_SIZE);
            return;
        }
        // 剩余可滚动距离不足一屏就补；补完 contentH 变大、剩余距离变宽，自然收敛
        double remain = (1.0 - scroll.getVvalue()) * (contentH - viewH);
        if (remain < 240) ensureFavRowsRendered(loadedVideoCount + VIDEO_PAGE_SIZE);
    }

    /**
     * 刷新尾部提示。已渲染完当前全部数据、但还在拉取时，提示"继续滚动加载"，
     * 免得用户滚到底发现不动，以为卡死。
     */
    private void refreshFavTailHint() {
        List<FavVideo> data = favRenderData;
        if (data == null) return;
        if (favStreaming && loadedVideoCount >= data.size()) {
            setFavStatus("继续向下滚动加载更多...");
        } else if (!favStreaming) {
            setFavStatus(null);
        }
    }

    /**
     * 加载收藏夹内容。<b>分页拉取，每拉到一页就立即渲染出来</b>，不等整个收藏夹拉完。
     * 大收藏夹动辄几十页、接口每页还要间隔 800ms，全拉完才显示会长时间停在"加载中"。
     */
    private void loadFavVideos(FavFolder folder, VBox container, ScrollPane scroll) {
        long fid = folder.id;
        String cacheKey = (folder.season ? "S" : "F") + fid;

        // 登记本次目标：淡出是异步的，回调执行时据此判断是否已被后续点击覆盖
        favPendingKey = cacheKey;

        if (favCache.containsKey(cacheKey)) {
            List<FavVideo> cached = favCache.get(cacheKey);
            // 命中缓存也要走过渡，否则切回已看过的收藏夹是硬切、只有首次拉取才平滑
            beginFavListSwitch(container, () -> {
                if (!cacheKey.equals(favPendingKey)) return;
                renderFavVideos(folder, cached, container, scroll, folder.title);
            });
            return;
        }
        if (favLoading.contains(cacheKey)) {
            // 同一收藏夹正被别处（比如切换 tab 前留下的后台线程）拉取。
            // 不能干等 return —— 那样这里就永远空白。等它拉完直接取缓存渲染。
            new Thread(() -> {
                while (favLoading.contains(cacheKey)) {
                    try { Thread.sleep(100); } catch (InterruptedException ie) { return; }
                }
                List<FavVideo> done = favCache.get(cacheKey);
                if (done == null) return;
                Platform.runLater(() -> {
                    if (!cacheKey.equals(favPendingKey)) return;
                    beginFavListSwitch(container, () -> {
                        if (!cacheKey.equals(favPendingKey)) return;
                        renderFavVideos(folder, done, container, scroll, folder.title);
                    });
                });
            }).start();
            return;
        }

        beginFavListSwitch(container, () -> {
            if (!cacheKey.equals(favPendingKey)) return;
            startFavStreamingLoad(folder, fid, container, scroll, cacheKey);
        });
    }

    /**
     * 切换收藏夹时的列表过渡：先把当前列表整体淡出，再换成新内容。
     * 命中缓存与走网络拉取两条路径都经过这里，保证观感一致。
     */
    private void beginFavListSwitch(VBox container, Runnable renderAction) {
        if (container.getChildren().isEmpty()) {
            renderAction.run();     // 首次进入没有旧内容，没必要淡出
            return;
        }
        if (favListFadeOut != null) favListFadeOut.stop();
        favListFadeOut = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(container.opacityProperty(), container.getOpacity()),
                        new KeyValue(container.translateYProperty(), container.getTranslateY())),
                new KeyFrame(Duration.millis(200),
                        new KeyValue(container.opacityProperty(), 0, Interpolator.EASE_OUT),
                        new KeyValue(container.translateYProperty(), -8, Interpolator.EASE_OUT)));
        favListFadeOut.setOnFinished(e -> {
            // 必须先恢复容器自身可见性：新行各自 opacity 0→1，嵌在透明容器里就看不见了
            container.setOpacity(1);
            container.setTranslateY(0);
            renderAction.run();
        });
        favListFadeOut.play();
    }

    private void startFavStreamingLoad(FavFolder folder, long fid, VBox container, ScrollPane scroll, String cacheKey) {
        // 边拉取边显示：数据源先建空的，之后每解析完一页就往里追加数据，
        // 但只把"用户看得到"的那部分渲染成节点，不会一股脑全建
        List<FavVideo> videos = new ArrayList<>();
        beginFavRender(folder, videos, container, scroll, folder.title);
        final int token = favRenderToken;
        // 此刻数据还是空的，只绑监听：边拉边滚也能补行，
        // 且加载完成后滚到底靠它继续出后面的行
        bindFavLazyRender(scroll);
        favStreaming = true;
        setFavStatus("加载中...");
        favLoading.add(cacheKey);

        new Thread(() -> {
            List<FavVideo> result = new ArrayList<>();   // 后台线程独占的完整结果，最终写进缓存
            try {
                FavPageSink sink = (page, total, done) -> {
                    if (!page.isEmpty()) result.addAll(page);
                    int loaded = result.size();
                    Platform.runLater(() -> {
                        if (token != favRenderToken) return;   // 期间切了别的收藏夹，丢弃这批
                        videos.addAll(page);                   // 只追加数据
                        if (!done) {
                            setFavStatus(total > 0
                                    ? "加载中... " + loaded + " / " + total
                                    : "加载中... 已加载 " + loaded + " 个");
                        }
                        // 首屏那批行还没建够就顺手补上；建够了就只更新数据，绝不预建
                        if (loadedVideoCount < VIDEO_PAGE_SIZE) {
                            ensureFavRowsRendered(VIDEO_PAGE_SIZE);
                        }
                        // 用户若已停在底部，新数据到达后 vvalue 不变、滚动监听不会再触发，
                        // 这里主动补一次，避免停在底部就再也出不来新行
                        topUpFavRowsIfNearBottom(scroll);
                        refreshFavTailHint();
                    });
                };
                // 追更的视频合集走 season/list，普通收藏夹走 resource/list
                if (folder.season) fetchSeasonContents(biliCookie, fid, sink);
                else fetchFavResources(biliCookie, fid, sink);
            } finally {
                // 顺序关键：必须先写缓存再移除 loading 标记。
                // 反过来的话，等待线程（轮询 favLoading）看到标记消失时缓存还没写/写失败，
                // 读到 null 就直接 return，收藏夹永远不渲染。
                favCache.put(cacheKey, result);
                favLoading.remove(cacheKey);
                // runLater 是 FIFO：上面各页的回调都已入队在前，这里收尾一定在它们之后执行
                Platform.runLater(() -> {
                    if (token != favRenderToken) return;
                    favStreaming = false;
                    if (videos.isEmpty()) {
                        setFavStatus("收藏夹为空");
                        return;
                    }
                    setFavStatus(null);
                    // 数据齐了：视口还没被填满说明条目很少，一次性全渲染无妨，
                    // 否则用户会看到列表只显示一部分、其余要靠滚到底才出
                    if (favRowsBox.getHeight() <= scroll.getHeight()) {
                        ensureFavRowsRendered(videos.size());
                    }
                    topUpFavRowsIfNearBottom(scroll);
                });
            }
        }).start();
    }

    private HBox createFavVideoRow(FavVideo video, int index, List<FavVideo> allVideos) {
        HBox row = new HBox(12);
        row.setPadding(new Insets(9, 12, 9, 12));
        row.setAlignment(Pos.CENTER_LEFT);
        row.setStyle("-fx-background-color:-card-bg;-fx-background-radius:6;-fx-cursor:hand;");

        Label playIcon = new Label("▶");
        playIcon.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:14px;");
        VBox info = new VBox(2);
        HBox.setHgrow(info, Priority.ALWAYS);
        Label titleLbl = new Label(resolveTitle(video.bvid, video.title));
        titleLbl.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:14px;-fx-font-weight:normal;");
        titleLbl.setMaxWidth(Double.MAX_VALUE);
        titleLbl.setEllipsisString("...");
        Label subLbl = new Label(video.upName + " · " + video.durationStr());
        subLbl.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
        info.getChildren().addAll(titleLbl, subLbl);

        Region sp = new Region();
        HBox.setHgrow(sp, Priority.ALWAYS);
        Label bvidLbl = new Label(video.isLocal() ? "本地" : video.bvid);
        bvidLbl.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        row.getChildren().addAll(playIcon, info, sp, bvidLbl);

        StackPane cell = new StackPane(row);
        cell.setPadding(new Insets(0));
        StackPane.setAlignment(row, Pos.CENTER_LEFT);

        StackPane indicator = new StackPane();
        indicator.setPrefSize(2, 32);
        indicator.setMaxSize(2, 32);
        indicator.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:1px;");
        indicator.setVisible(false);
        indicator.setMouseTransparent(true);
        StackPane.setAlignment(indicator, Pos.CENTER_LEFT);
        indicator.setTranslateX(4);

        StackPane hoverFrame = new StackPane();
        hoverFrame.setMinSize(0, 0);
        hoverFrame.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        hoverFrame.setBackground(new Background(new BackgroundFill(Color.web(C_PRIMARY, 0.10), new CornerRadii(6), Insets.EMPTY)));
        hoverFrame.setBorder(new Border(new BorderStroke(Color.web(C_PRIMARY, 0.40), BorderStrokeStyle.SOLID, new CornerRadii(6), new BorderWidths(1))));
        hoverFrame.setOpacity(0);
        hoverFrame.setTranslateX(4);
        hoverFrame.setTranslateY(4);
        hoverFrame.setMouseTransparent(true);

        cell.getChildren().add(indicator);
        cell.getChildren().add(hoverFrame);

        HBox wrapper = new HBox(cell);
        HBox.setHgrow(cell, Priority.ALWAYS);
        wrapper.setAlignment(Pos.CENTER_LEFT);

        // hover 反馈只用 hoverFrame 的淡入淡出（进出 150ms / 220ms 缓动）。
        // 原来这里还叠了一次 row.setStyle 背景硬切；且退出时无条件刷回白色，
        // 会把选中行的淡蓝底覆盖掉。两处硬切一并删除，手感更干净也修了选中态 bug。
        wrapper.setOnMouseEntered(e -> {
            // 快速划过时先停掉上一段，避免两条动画同帧抢 opacity 造成闪烁
            if (wrapper.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
            Timeline in = new Timeline(new KeyFrame(Duration.ZERO, new KeyValue(hoverFrame.opacityProperty(), hoverFrame.getOpacity()), new KeyValue(hoverFrame.translateXProperty(), hoverFrame.getTranslateX()), new KeyValue(hoverFrame.translateYProperty(), hoverFrame.getTranslateY())), new KeyFrame(Duration.millis(150), new KeyValue(hoverFrame.opacityProperty(), 1.0, Interpolator.EASE_OUT), new KeyValue(hoverFrame.translateXProperty(), 0.0, Interpolator.EASE_OUT), new KeyValue(hoverFrame.translateYProperty(), 0.0, Interpolator.EASE_OUT)));
            wrapper.getProperties().put("hoverTL", in);
            in.play();
        });
        wrapper.setOnMouseExited(e -> {
            if (wrapper.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
            Timeline out = new Timeline(new KeyFrame(Duration.ZERO, new KeyValue(hoverFrame.opacityProperty(), hoverFrame.getOpacity()), new KeyValue(hoverFrame.translateXProperty(), hoverFrame.getTranslateX()), new KeyValue(hoverFrame.translateYProperty(), hoverFrame.getTranslateY())), new KeyFrame(Duration.millis(220), new KeyValue(hoverFrame.opacityProperty(), 0.0, Interpolator.EASE_OUT), new KeyValue(hoverFrame.translateXProperty(), 4.0, Interpolator.EASE_OUT), new KeyValue(hoverFrame.translateYProperty(), 4.0, Interpolator.EASE_OUT)));
            wrapper.getProperties().put("hoverTL", out);
            out.setOnFinished(ev -> hoverFrame.setOpacity(0));
            out.play();
        });

        wrapper.setOnMouseClicked(e -> {
            System.out.println("[fav] 选择视频: " + video.title + " (" + video.bvid + ")");
            bindQueueFromView(video);
            playTrack(video);

            wrapper.setOpacity(0.72);
            Timeline tl = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(wrapper.opacityProperty(), 0.72)),
                    new KeyFrame(Duration.millis(280), new KeyValue(wrapper.opacityProperty(), 1.0, Interpolator.EASE_OUT))
            );
            tl.play();

            if (mainContentCache == null) mainContentCache = createMainContent();
            switchPage(mainContentCache);
        });

        return wrapper;
    }

    // ==================== 自定义 Cell ====================
    private static class SmoothFavListCell extends ListCell<FavFolder> {
        private final ObjectProperty<Color> bg = new SimpleObjectProperty<>(themeColor("white"));
        private Timeline colorAnim;

        SmoothFavListCell() {
            setTextFill(themeColor("favCellText"));
            setFont(Font.font(12));
            setPadding(new Insets(7, 12, 7, 12));
            // 固定行高：未选中收藏夹时按钮区单元格是空的，高度会塌成 padding 高度，
            // 弹出层按它算高就会明显不够、内容顶出下边框
            setPrefHeight(COMBO_ROW_H);
            setMinHeight(COMBO_ROW_H);
            bg.addListener((obs, o, n) -> applyBg(n));
            applyBg(bg.get());

            hoverProperty().addListener((obs, wasHover, isHover) -> {
                if (isSelected()) return;
                animateBgTo(isHover ? themeColor("rightBg") : themeColor("white"));
            });
        }

        @Override
        protected void updateItem(FavFolder item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setText(null);
                setGraphic(null);
                return;
            }
            setText(item.title + " (" + item.count + ")");
            if (isSelected()) animateBgTo(themeColor("btnBg"));
            else if (!isHover()) animateBgTo(themeColor("white"));
        }

        private void applyBg(Color c) {
            if (c == null) return;
            // 用 setBackground 而非 setStyle：动画每帧都会调到这里，setStyle 会逐帧重解析 CSS 并重排
            setBackground(new Background(new BackgroundFill(c, new CornerRadii(4), Insets.EMPTY)));
        }

        private void animateBgTo(Color target) {
            if (colorAnim != null) colorAnim.stop();
            Color start = bg.get();
            colorAnim = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(bg, start, Interpolator.LINEAR)),
                    new KeyFrame(Duration.millis(140), new KeyValue(bg, target, Interpolator.EASE_BOTH))
            );
            colorAnim.play();
        }
    }

    private void bindPopupFade(ComboBox<?> combo) {
        combo.setOnShowing(e -> {
            new AnimationTimer() {
                int tries = 0;
                @Override
                public void handle(long now) {
                    if (tries++ > 15) { stop(); return; }
                    Node lv = combo.lookup(".combo-box-popup .list-view");
                    if (lv != null) {
                        stop();
                        lv.setOpacity(0);
                        lv.setTranslateY(-4);
                        Timeline in = new Timeline(
                                new KeyFrame(Duration.ZERO,
                                        new KeyValue(lv.opacityProperty(), 0, Interpolator.EASE_OUT),
                                        new KeyValue(lv.translateYProperty(), -4, Interpolator.EASE_OUT)),
                                new KeyFrame(Duration.millis(150),
                                        new KeyValue(lv.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                                        new KeyValue(lv.translateYProperty(), 0, Interpolator.EASE_OUT))
                        );
                        in.play();
                    }
                }
            }.start();
        });
        combo.setOnHidden(e -> {
            Node lv = combo.lookup(".combo-box-popup .list-view");
            if (lv != null) { lv.setOpacity(1.0); lv.setTranslateY(0); }
        });
    }

    private void bindComboHoverScale(ComboBox<?> combo) {
        combo.setOnMouseEntered(e -> {
            ScaleTransition st = new ScaleTransition(Duration.millis(100), combo);
            st.setToX(1.02); st.setToY(1.02); st.play();
        });
        combo.setOnMouseExited(e -> {
            ScaleTransition st = new ScaleTransition(Duration.millis(100), combo);
            st.setToX(1.0); st.setToY(1.0); st.play();
        });
    }

    // ==================== B 站 API ====================
    private String fetchVideoCoverPic(String bvid) {
        try {
            URL url = new URL("https://api.bilibili.com/x/web-interface/view?bvid=" + bvid);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
            conn.setRequestProperty("Referer", "https://www.bilibili.com/");
            if (biliCookie != null && !biliCookie.isEmpty()) conn.setRequestProperty("Cookie", biliCookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            String json = sb.toString();
            if (!json.contains("\"code\":0")) return null;
            Matcher m = Pattern.compile("\"pic\":\"([^\"]+)\"").matcher(json);
            if (m.find()) return m.group(1).replace("\\/", "/");
        } catch (Exception e) {
            System.out.println("[cover] 获取封面失败 " + bvid + ": " + e.getMessage());
        }
        return null;
    }

    private long fetchUserMid(String cookie) {
        try {
            URL url = new URL("https://api.bilibili.com/x/web-interface/nav");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            conn.setRequestProperty("Cookie", cookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            Matcher m = Pattern.compile("\"mid\":(\\d+)").matcher(sb.toString());
            if (m.find()) return Long.parseLong(m.group(1));
        } catch (Exception e) {
            System.out.println("[nav] 获取 mid 失败: " + e.getMessage());
        }
        return 0;
    }

    private List<FavFolder> fetchFavFolders(String cookie, long mid) {
        return fetchFavFolders(cookie, mid, false);
    }

    // collected=false 拉"创建的收藏夹"，true 拉"我追的合集"
    private List<FavFolder> fetchFavFolders(String cookie, long mid, boolean collected) {
        List<FavFolder> result = new ArrayList<>();
        try {
            String type = collected ? "collected" : "created";
            URL url = new URL("https://api.bilibili.com/x/v3/fav/folder/" + type + "/list?up_mid=" + mid + "&pn=1&ps=20");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
            conn.setRequestProperty("Referer", "https://space.bilibili.com/" + mid + "/favlist");
            conn.setRequestProperty("Cookie", cookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            String json = sb.toString();
            System.out.println("[fav] " + type + "/list 响应前 300 字符: "
                    + (json.length() > 300 ? json.substring(0, 300) : json));
            if (!json.contains("\"code\":0")) {
                System.out.println("[fav] " + type + "/list 接口 code 非 0，可能未登录或风控");
                return result;
            }
            if (json.contains("\"data\":null")) {
                System.out.println("[fav] " + type + "/list data 为 null —— collected 必须登录且只能查自己，cookie 可能失效");
                return result;
            }
            int listIdx = json.indexOf("\"list\":[");
            if (listIdx < 0) {
                System.out.println("[fav] " + type + "/list data 为 null 或没有 list 数组");
                return result;
            }
            int arrStart = json.indexOf('[', listIdx);
            int arrEnd = findJsonArrayEnd(json, arrStart);
            if (arrEnd < 0) return result;
            List<String> objs = new ArrayList<>();
            sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
            int seasonCount = 0;
            for (String obj : objs) {
                long fid = findLong(obj, "\"id\"");
                String t = findString(obj, "title");
                long mc = findLong(obj, "\"media_count\"");
                if (fid > 0 && t != null && !t.isEmpty()) {
                    // collected/list 会把"关注的别人收藏夹"和"追更的视频合集"混在一起返回，靠 attr 区分：
                    //   attr=22 关注的别人收藏夹
                    //   attr=0  追更视频合集
                    //   attr=1  已失效
                    boolean isSeason = false;
                    if (collected) {
                        long attr = findLong(obj, "\"attr\"");
                        isSeason = (attr == 0);
                    }
                    if (isSeason) seasonCount++;
                    result.add(new FavFolder(fid, t, (int) mc, isSeason));
                }
            }
            System.out.println("[fav] " + type + "/list 解析到 " + result.size() + " 个收藏夹"
                    + (collected ? "（其中追更合集 " + seasonCount + " 个）" : ""));
        } catch (Exception e) {
            System.out.println("[fav] 获取收藏夹列表失败: " + e.getMessage());
        }
        return result;
    }

    /**
     * 获取"我追的合集"列表。
     * 调 x/v3/fav/folder/collected/list，过滤 type=21 的条目。
     * 老的 /x/space/fav/season/list（不带 season_id）已废弃，返回 -400。
     */
    private List<FavFolder> fetchSeasonFolders(String cookie, long mid) {
        List<FavFolder> result = new ArrayList<>();
        try {
            String urlStr = "https://api.bilibili.com/x/v3/fav/folder/collected/list"
                    + "?pn=1&ps=20&up_mid=" + mid + "&platform=web";
            URL url = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            conn.setRequestProperty("Referer", "https://space.bilibili.com/" + mid + "/favlist");
            conn.setRequestProperty("Cookie", cookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            String json = sb.toString();
            if (!json.contains("\"code\":0")) return result;
            int listIdx = json.indexOf("\"list\"");
            if (listIdx < 0) return result;
            int arrStart = json.indexOf('[', listIdx);
            if (arrStart < 0) return result;
            int arrEnd = findJsonArrayEnd(json, arrStart);
            if (arrEnd < 0) return result;
            List<String> objs = new ArrayList<>();
            sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
            for (String obj : objs) {
                long id = findLong(obj, "\"id\"");
                String title = findString(obj, "\"title\"");
                long mc = findLong(obj, "\"media_count\"");
                long type = findLong(obj, "\"type\"");
                // collected/list 返回混合列表：type=22 关注的别人收藏夹 / type=21 追更合集
                // 只保留合集条目，且 season=true，让 loadFavVideos 自动分流到 fetchSeasonContents
                if (id > 0 && title != null && (type == 21 || type == 0)) {
                    result.add(new FavFolder(id, title, (int) mc, true));
                }
            }
            System.out.println("[season] collected/list 解析到 " + result.size() + " 个追更合集");
        } catch (Exception e) {
            System.out.println("[season] 获取合集列表失败: " + e.getMessage());
        }
        return result;
    }

    // 从 arrStart（指向 '['）找到匹配的数组结束下标（不含），字符串内的括号不计数
    private int findJsonArrayEnd(String json, int arrStart) {
        int depth = 0;
        boolean inStr = false;
        for (int i = arrStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == '"') inStr = false;
            } else if (c == '"') inStr = true;
            else if (c == '[') depth++;
            else if (c == ']') { depth--; if (depth == 0) return i + 1; }
        }
        return -1;
    }

    // 把 array（以 '[' 开头）中的顶层 {..} 对象逐个切片到 out
    private void sliceJsonObjects(String array, List<String> out) {
        int pos = 0;
        while (true) {
            int s = array.indexOf('{', pos);
            if (s < 0) return;
            int depth = 0;
            boolean inStr = false;
            int e = -1;
            for (int i = s; i < array.length(); i++) {
                char c = array.charAt(i);
                if (inStr) {
                    if (c == '\\') i++;
                    else if (c == '"') inStr = false;
                } else if (c == '"') inStr = true;
                else if (c == '{') depth++;
                else if (c == '}') { depth--; if (depth == 0) { e = i + 1; break; } }
            }
            if (e < 0) return;
            out.add(array.substring(s, e));
            pos = e;
        }
    }

    // ==================== 追番与追剧 ====================
    private List<BangumiItem> fetchBangumiFollows(String cookie, long mid) {
        List<BangumiItem> result = new ArrayList<>();
        try {
            for (int type = 1; type <= 2; type++) {
                URL url = new URL("https://api.bilibili.com/x/space/bangumi/follow/list?vmid=" + mid
                        + "&type=" + type + "&follow_status=0&pn=1&ps=50&order=pubdate");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
                conn.setRequestProperty("Referer", "https://www.bilibili.com/");
                conn.setRequestProperty("Cookie", cookie);
                conn.connect();
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line; while ((line = br.readLine()) != null) sb.append(line);
                }
                conn.disconnect();
                String json = sb.toString();
                if (!json.contains("\"code\":0")) continue;
                int listIdx = json.indexOf("\"list\":[");
                if (listIdx < 0) continue;
                int arrStart = json.indexOf('[', listIdx);
                int arrEnd = findJsonArrayEnd(json, arrStart);
                if (arrEnd < 0) continue;
                List<String> objs = new ArrayList<>();
                sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
                for (String obj : objs) {
                    Long sid = findStringLong(obj, "season_id");
                    if (sid != null) {
                        String t = findString(obj, "title");
                        String cv = findString(obj, "cover");
                        String badge = findString(obj, "badge");
                        String idxShow = findString(obj, "index_show");
                        String b = (badge == null || badge.isEmpty() ? "" : badge)
                                + (idxShow != null && !idxShow.isEmpty() ? " · " + idxShow : "");
                        result.add(new BangumiItem(sid, t == null ? "未知" : t, cv == null ? "" : cv, b, type));
                    }
                }
                Thread.sleep(300);
            }
        } catch (Exception e) {
            System.out.println("[bangumi] 获取追番/追剧列表失败: " + e.getMessage());
        }
        return result;
    }

    private List<FavVideo> fetchSeasonEps(String cookie, long seasonId) {
        List<FavVideo> result = new ArrayList<>();
        try {
            URL url = new URL("https://api.bilibili.com/pgc/view/web/season?season_id=" + seasonId);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            conn.setRequestProperty("Referer", "https://www.bilibili.com/");
            conn.setRequestProperty("Cookie", cookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            String json = sb.toString();
            int epsIdx = json.indexOf("\"episodes\":[");
            if (epsIdx < 0) return result;
            int arrStart = json.indexOf('[', epsIdx);
            int arrEnd = findJsonArrayEnd(json, arrStart);
            if (arrEnd < 0) return result;
            List<String> objs = new ArrayList<>();
            sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
            for (String obj : objs) {
                String bvid = findString(obj, "bvid");
                if (bvid != null && !bvid.isEmpty()) {
                    String t = findString(obj, "title");
                    String lt = findString(obj, "long_title");
                    Long dur = findStringLong(obj, "duration");
                    String label = (t == null ? "" : t)
                            + (lt != null && !lt.isEmpty() && !lt.equals(t) ? " " + lt : "");
                    result.add(new FavVideo(bvid, label.isEmpty() ? "未知剧集" : label, "番剧",
                            dur == null ? 0 : dur.intValue()));
                }
            }
        } catch (Exception e) {
            System.out.println("[bangumi] 获取剧集列表失败: " + e.getMessage());
        }
        return result;
    }

    private String findString(String json, String key) {
        String pureKey = key.replace("\"", "");
        Pattern p = Pattern.compile("\"" + pureKey + "\":\"((?:[^\"\\\\]|\\\\.)*)\"");
        Matcher m = p.matcher(json);
        if (m.find()) return m.group(1);
        return null;
    }

    private Long findStringLong(String json, String key) {
        String pureKey = key.replace("\"", "");
        Matcher m = Pattern.compile("\"" + pureKey + "\":(-?\\d+)").matcher(json);
        if (m.find()) return Long.parseLong(m.group(1));
        return null;
    }

    private int findInt(String json, String key) {
        int idx = json.indexOf(key);
        if (idx < 0) return 0;
        int colon = json.indexOf(':', idx);
        if (colon < 0) return 0;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        while (i < json.length() && Character.isDigit(json.charAt(i))) i++;
        if (start == i) return 0;
        try { return Integer.parseInt(json.substring(start, i)); } catch (NumberFormatException e) { return 0; }
    }

    private long findLong(String json, String key) {
        int idx = json.indexOf(key);
        if (idx < 0) return 0;
        int colon = json.indexOf(':', idx);
        if (colon < 0) return 0;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        int start = i;
        while (i < json.length() && Character.isDigit(json.charAt(i))) i++;
        if (start == i) return 0;
        try { return Long.parseLong(json.substring(start, i)); } catch (NumberFormatException e) { return 0; }
    }

    private boolean parseOneVideo(String obj, List<FavVideo> result, Set<String> seenBvids) {
        try {
            String bvid = findString(obj, "\"bvid\"");
            if (bvid == null || bvid.length() < 10 || !bvid.startsWith("BV")) return false;
            if (!seenBvids.add(bvid)) return false;
            int type = findInt(obj, "\"type\"");
            if (type != 2 && type != 12) return false;
            // 已失效视频：attr 的 bit0 置位表示被删除/下架，加载时直接忽略，不进入列表
            long attr = findLong(obj, "\"attr\"");
            if ((attr & 1L) != 0) return false;
            String rawTitle = findString(obj, "\"title\"");
            if (rawTitle == null || rawTitle.isEmpty()) return false;
            String title = unescapeAndCleanTitle(rawTitle);
            int duration = findInt(obj, "\"duration\"");
            String up = "";
            int upperIdx = obj.indexOf("\"upper\"");
            if (upperIdx >= 0) {
                String upperObj = obj.substring(upperIdx);
                up = findString(upperObj, "\"name\"");
            }
            if (up == null) up = "";
            result.add(new FavVideo(bvid, title, up, duration));
            return true;
        } catch (Exception e) { return false; }
    }

    // 追更的视频合集内容：/x/space/fav/season/list（参数是 season_id，与收藏夹的 resource/list 不同）
    /**
     * 分页拉取追更合集内容。
     *
     * @param sink 非空时每解析完一页就回调一次（子线程调用），用于边拉取边显示；传 null 则只返回完整结果
     */
    private List<FavVideo> fetchSeasonContents(String cookie, long seasonId, FavPageSink sink) {
        List<FavVideo> result = new ArrayList<>();
        Set<String> seenBvids = new HashSet<>();
        try {
            int pn = 1;
            int total = 0;
            while (true) {
                URL url = new URL("https://api.bilibili.com/x/space/fav/season/list"
                        + "?season_id=" + seasonId + "&pn=" + pn + "&ps=36"
                        + "&web_location=333.1387"
                        + "&x-bili-locale-json=%7B%22c_locale%22%3A%7B%22language%22%3A%22zh%22%2C%22script%22%3A%22Hans%22%7D%2C%22always_translate%22%3Afalse%7D"
                        + "&x-bili-device-req-json=%7B%22platform%22%3A%22web%22%2C%22device%22%3A%22pc%22%2C%22spmid%22%3A%22333.1387%22%2C%22mobi_app%22%3A%22web_cn%22%7D");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
                conn.setRequestProperty("Referer", "https://www.bilibili.com/");
                conn.setRequestProperty("Cookie", cookie);
                conn.connect();
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line; while ((line = br.readLine()) != null) sb.append(line);
                }
                conn.disconnect();
                String json = sb.toString();
                if (!json.contains("\"code\":0")) break;
                if (total == 0) {
                    Matcher tm = Pattern.compile("\"media_count\":(\\d+)").matcher(json);
                    if (tm.find()) total = Integer.parseInt(tm.group(1));
                }
                int mediasIdx = json.indexOf("\"medias\":[");
                if (mediasIdx < 0) break;
                int arrStart = json.indexOf('[', mediasIdx);
                int arrEnd = findJsonArrayEnd(json, arrStart);
                if (arrEnd < 0) break;
                List<String> objs = new ArrayList<>();
                sliceJsonObjects(json.substring(arrStart, arrEnd), objs);
                if (objs.isEmpty()) break;
                List<FavVideo> page = new ArrayList<>();
                for (String obj : objs) {
                    // 合集条目没有 type 字段，不能复用 parseOneVideo（它要求 type 为 2 或 12，会把合集视频全过滤掉）
                    String bvid = findString(obj, "\"bvid\"");
                    if (bvid == null || bvid.length() < 10 || !bvid.startsWith("BV")) continue;
                    if (!seenBvids.add(bvid)) continue;
                    String title = unescapeAndCleanTitle(findString(obj, "\"title\""));
                    int duration = findInt(obj, "\"duration\"");
                    String up = "";
                    int upperIdx = obj.indexOf("\"upper\"");
                    if (upperIdx >= 0) {
                        up = findString(obj.substring(upperIdx), "\"name\"");
                    }
                    if (up == null) up = "";
                    page.add(new FavVideo(bvid, title, up, duration));
                }
                boolean hasMore = json.contains("\"has_more\":true") || json.contains("\"has_more\":1");
                if (!page.isEmpty()) result.addAll(page);
                // 每页解析完就往外报，UI 可以先把这一页渲染出来
                if (sink != null) sink.onPage(page, total, !hasMore);
                if (!hasMore) break;
                pn++;
                if (pn > 50) break;
            }
            // 收尾通知：让调用方无论从哪个分支退出都能收到"已结束"
            if (sink != null) sink.onPage(List.of(), total, true);
            System.out.println("[fav] season/list season_id=" + seasonId + " 解析到 " + result.size() + " 个视频");
        } catch (Exception e) {
            System.out.println("[fav] 获取合集内容失败: " + e.getMessage());
        }
        return result;
    }

    private List<FavVideo> fetchFavResources(String cookie, long mediaId) {
        return fetchFavResources(cookie, mediaId, null);
    }

    /**
     * 分页拉取收藏夹内容。
     *
     * @param sink 非空时每解析完一页就回调一次（子线程调用），用于边拉取边显示；传 null 则只返回完整结果
     */
    private List<FavVideo> fetchFavResources(String cookie, long mediaId, FavPageSink sink) {
        List<FavVideo> result = new ArrayList<>();
        Set<String> seenBvids = new HashSet<>();
        int skipped = 0;
        try {
            int pn = 1;
            int total = 0;
            while (true) {
                URL url = new URL("https://api.bilibili.com/x/v3/fav/resource/list"
                        + "?media_id=" + mediaId + "&pn=" + pn + "&ps=20&order=mtime&type=0&platform=web");
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
                conn.setRequestProperty("Referer", "https://www.bilibili.com/");
                conn.setRequestProperty("Cookie", cookie);
                conn.connect();
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line; while ((line = br.readLine()) != null) sb.append(line);
                }
                conn.disconnect();
                String json = sb.toString();
                if (!json.contains("\"code\":0")) break;
                // 第一页响应里 info.media_count 即收藏夹媒体总数，用于计算加载百分比
                if (total == 0) {
                    Matcher tm = Pattern.compile("\"media_count\":(\\d+)").matcher(json);
                    if (tm.find()) total = Integer.parseInt(tm.group(1));
                }
                int mediasIdx = json.indexOf("\"medias\":[");
                if (mediasIdx < 0) break;
                int arrStart = json.indexOf('[', mediasIdx);
                int bracketCount = 0, arrEnd = -1;
                for (int i = arrStart; i < json.length(); i++) {
                    if (json.charAt(i) == '[') bracketCount++;
                    if (json.charAt(i) == ']') bracketCount--;
                    if (bracketCount == 0) { arrEnd = i; break; }
                }
                if (arrEnd < 0) break;
                String arrContent = json.substring(arrStart + 1, arrEnd);
                List<FavVideo> page = new ArrayList<>();
                int depth = 0, objStart = -1;
                for (int i = 0; i < arrContent.length(); i++) {
                    char c = arrContent.charAt(i);
                    if (c == '{') { if (depth == 0) objStart = i; depth++; }
                    else if (c == '}') {
                        depth--;
                        if (depth == 0 && objStart >= 0) {
                            if (!parseOneVideo(arrContent.substring(objStart, i + 1), page, seenBvids)) skipped++;
                            objStart = -1;
                        }
                    }
                }
                boolean hasMore = json.contains("\"has_more\":true") || json.contains("\"has_more\":1");
                if (!page.isEmpty()) result.addAll(page);
                // 每页解析完就往外报，UI 可以先把这一页渲染出来
                if (sink != null) sink.onPage(page, total, !hasMore);
                if (!hasMore) break;
                pn++;
                if (pn > 50) break;
                Thread.sleep(800);
            }
            // 收尾通知：让调用方无论从哪个分支退出都能收到"已结束"
            if (skipped > 0) System.out.println("[fav] 已忽略 " + skipped + " 个失效视频");
            if (sink != null) sink.onPage(List.of(), total, true);
        } catch (Exception e) {
            System.out.println("[fav] 拉收藏夹失败: " + e);
        }
        return result;
    }

    // ==================== 头像 ====================
    private void loadAvatar(String cookie) {
        new Thread(() -> {
            String faceUrl = fetchUserAvatar(cookie);
            Platform.runLater(() -> {
                if (faceUrl != null) {
                    avatarImg.setImage(new Image(faceUrl, 32, 32, true, true));
                    avatarImg.setVisible(true);
                    avatarPlaceholder.setVisible(false);
                } else {
                    avatarPlaceholder.setText("V");
                    avatarPlaceholder.setStyle("-fx-background-color:" + theme("avatarOnline") + ";-fx-background-radius:50%;-fx-text-fill:white;-fx-font-size:16px;-fx-font-weight:bold;");
                    avatarImg.setVisible(false);
                    avatarPlaceholder.setVisible(true);
                }
            });
        }).start();
    }

    private static String fetchUserAvatar(String cookie) {
        try {
            URL url = new URL("https://api.bilibili.com/x/web-interface/nav");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            conn.setRequestProperty("Cookie", cookie);
            conn.connect();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                String line; while ((line = br.readLine()) != null) sb.append(line);
            }
            conn.disconnect();
            Matcher m = Pattern.compile("\"face\":\"([^\"]+)\"").matcher(sb.toString());
            if (m.find()) return m.group(1).replace("\\/", "/");
        } catch (Exception e) {
            System.out.println("[nav] 获取头像失败: " + e.getMessage());
        }
        return null;
    }

    // ==================== 工具 ====================
    private static String formatTime(double ms) {
        if (ms <= 0 || ms == Double.MAX_VALUE) return "0:00";
        long s = (long) (ms / 1000);
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    private BorderPane createPlaceholder(String text) {
        BorderPane p = new BorderPane();
        p.setStyle("-fx-background-color:transparent;");
        Label lbl = new Label(text);
        lbl.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:16px;");
        p.setCenter(lbl);
        return p;
    }

    // ==================== 搜索页 ====================

    /** 搜索页：搜索卡片 + 结果卡片，视觉沿用设置页卡片风格 */
    private HBox createSearchPage() {
        HBox root = new HBox();
        root.setStyle("-fx-background-color:transparent;");

        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        // ---- 搜索输入 ----
        searchField = new TextField();
        searchField.setPromptText("搜索 B 站视频、歌名或 UP 主");
        searchField.setPrefHeight(36);
        // 固定高度：结果列表出现/消失时不让输入框被布局压缩变细
        searchField.setMinHeight(36);
        searchField.setMaxHeight(36);
        searchField.setStyle("-fx-background-color:" + rgba(C_PANEL, 0.94) + ";"
                + "-fx-background-radius:8;"
                + "-fx-border-color:" + theme("cardBorder") + ";"
                + "-fx-border-radius:8;"
                + "-fx-border-width:1;"
                + "-fx-padding:0 12;"
                + "-fx-font-size:13px;"
                + "-fx-text-fill:" + C_TEXT + ";"
                + "-fx-prompt-text-fill:" + C_SUB + ";");
        HBox.setHgrow(searchField, Priority.ALWAYS);

        // 输入框清空按钮：有内容时才出现，点一下回到空态
        Button clearFieldBtn = new Button("×");
        clearFieldBtn.setPrefSize(28, 28);
        clearFieldBtn.setMinSize(28, 28);
        clearFieldBtn.setStyle("-fx-background-color:transparent;-fx-text-fill:" + C_SUB
                + ";-fx-font-size:15px;-fx-cursor:hand;-fx-padding:0;");
        clearFieldBtn.setVisible(false);
        clearFieldBtn.setManaged(false);
        clearFieldBtn.setOnAction(e -> {
            searchField.clear();
            searchField.requestFocus();
        });
        searchField.textProperty().addListener((o, ov, nv) -> {
            boolean has = nv != null && !nv.isEmpty();
            clearFieldBtn.setVisible(has);
            clearFieldBtn.setManaged(has);
        });

        Button searchBtn = new Button("搜索");
        searchBtn.setPrefHeight(36);
        searchBtn.setMinHeight(36);
        searchBtn.setMaxHeight(36);
        searchBtn.setStyle("-fx-background-color:" + C_PRIMARY + ";"
                + "-fx-text-fill:white;"
                + "-fx-font-size:13px;"
                + "-fx-background-radius:8;"
                + "-fx-padding:0 22;"
                + "-fx-cursor:hand;");
        attachBtnHover(searchBtn);   // 与播放页播放键相同的 hover 放大 + 阴影反馈
        searchBtnRef = searchBtn;
        searchBtn.setOnAction(e -> {
            // 与播放键点击一致的缩放回弹
            searchBtn.setScaleX(0.97);
            searchBtn.setScaleY(0.97);
            searchBtn.setOpacity(0.93);
            Timeline tl = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(searchBtn.scaleXProperty(), 0.97, Interpolator.EASE_OUT),
                            new KeyValue(searchBtn.scaleYProperty(), 0.97, Interpolator.EASE_OUT),
                            new KeyValue(searchBtn.opacityProperty(), 0.93, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(200),
                            new KeyValue(searchBtn.scaleXProperty(), 1.0, Interpolator.EASE_OUT),
                            new KeyValue(searchBtn.scaleYProperty(), 1.0, Interpolator.EASE_OUT),
                            new KeyValue(searchBtn.opacityProperty(), 1.0, Interpolator.EASE_OUT)));
            tl.play();
            doSearch(searchField.getText());
        });
        searchField.setOnAction(e -> doSearch(searchField.getText()));

        HBox inputRow = new HBox(10, searchField, clearFieldBtn, searchBtn);
        inputRow.setAlignment(Pos.CENTER_LEFT);
        inputRow.setMinHeight(Region.USE_PREF_SIZE);

        // 最近搜索：只在"没有结果"时露出，点一下就再搜一次
        searchHistoryBox = new HBox(8);
        searchHistoryBox.setAlignment(Pos.CENTER_LEFT);
        searchHistoryBox.setPadding(new Insets(10, 0, 0, 0));
        searchHistoryBox.setVisible(false);
        searchHistoryBox.setManaged(false);

        VBox searchCard = createSettingsCard("搜索", inputRow, searchHistoryBox);
        searchCard.setMaxWidth(Double.MAX_VALUE);

        // ---- 结果 ----
        searchStatusLabel = new Label("输入关键词后回车，或点右侧「搜索」");
        searchStatusLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
        searchStatusLabel.setPadding(new Insets(0, 0, 8, 0));

        searchResultsBox = new VBox(2);
        // 结果列表独立滚动（和歌单页一致）：缓动滚轮 + 静止半隐滚动条 + 上下边缘渐隐
        ScrollPane resultScroll = new ScrollPane(searchResultsBox);
        resultScroll.setFitToWidth(true);
        resultScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        resultScroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;-fx-border-color:transparent;");
        attachSmoothVerticalScroll(resultScroll);
        attachScrollbarAutoFade(resultScroll);
        StackPane resultWrap = wrapWithEdgeFade(resultScroll, theme("panel"));
        attachBackToTop(resultWrap, resultScroll);

        // 卡片手工搭（不用 createSettingsCard）：滚动区需要 VGrow 撑满卡片高度，
        // createSettingsCard 内部的普通 VBox 不会让子节点长高，列表就会一直按内容高度往上顶。
        Label resultHeader = new Label("搜索结果");
        resultHeader.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:14px;-fx-font-weight:bold;");
        resultHeader.setPadding(new Insets(0, 0, 10, 0));
        VBox resultCard = new VBox(0, resultHeader, searchStatusLabel, resultWrap);
        resultCard.setPadding(new Insets(16, 20, 16, 20));
        resultCard.setStyle("-fx-background-color:-card-bg;-fx-background-radius:10;-fx-border-color:"
                + theme("cardBorder") + ";-fx-border-width:1;-fx-border-radius:10;");
        resultCard.setMaxWidth(Double.MAX_VALUE);
        VBox.setVgrow(resultWrap, Priority.ALWAYS);
        VBox.setVgrow(resultCard, Priority.ALWAYS);
        // 卡片悬停阴影与歌单页/设置页卡片一致：平时微弱灰影，悬停变蓝并轻轻浮起
        DropShadow resultShadow = new DropShadow(8, 0, 2, Color.rgb(0, 0, 0, 0.04));
        resultCard.setEffect(resultShadow);
        resultCard.setOnMouseEntered(e -> {
            if (resultCard.getProperties().get("cardHoverTL") instanceof Timeline prev) prev.stop();
            Timeline t = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(resultShadow.colorProperty(), resultShadow.getColor()),
                            new KeyValue(resultShadow.radiusProperty(), resultShadow.getRadius()),
                            new KeyValue(resultCard.translateYProperty(), resultCard.getTranslateY())),
                    new KeyFrame(Duration.millis(260),
                            new KeyValue(resultShadow.colorProperty(), Color.web(C_PRIMARY, 0.25), Interpolator.EASE_OUT),
                            new KeyValue(resultShadow.radiusProperty(), 16.0, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(320),
                            new KeyValue(resultCard.translateYProperty(), -2.0, Interpolator.EASE_BOTH)));
            resultCard.getProperties().put("cardHoverTL", t);
            t.play();
        });
        resultCard.setOnMouseExited(e -> {
            if (resultCard.getProperties().get("cardHoverTL") instanceof Timeline prev) prev.stop();
            Timeline t = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(resultShadow.colorProperty(), resultShadow.getColor()),
                            new KeyValue(resultShadow.radiusProperty(), resultShadow.getRadius()),
                            new KeyValue(resultCard.translateYProperty(), resultCard.getTranslateY())),
                    new KeyFrame(Duration.millis(280),
                            new KeyValue(resultShadow.colorProperty(), Color.rgb(0, 0, 0, 0.04), Interpolator.EASE_OUT),
                            new KeyValue(resultShadow.radiusProperty(), 8.0, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(340),
                            new KeyValue(resultCard.translateYProperty(), 0.0, Interpolator.EASE_BOTH)));
            resultCard.getProperties().put("cardHoverTL", t);
            t.play();
        });

        content.getChildren().addAll(searchCard, resultCard);
        content.setFillWidth(true);
        HBox.setHgrow(content, Priority.ALWAYS);
        root.getChildren().add(content);

        // 切走再回来：恢复上次的搜索结果；没有结果时露出最近搜索
        if (!searchResults.isEmpty()) {
            renderSearchResults();
            searchStatusLabel.setText("共 " + searchResults.size() + " 个结果");
        } else {
            rebuildSearchHistory();
        }
        return root;
    }

    private void doSearch(String keyword) {
        if (searchStatusLabel == null || searchResultsBox == null) return;
        String kw = keyword == null ? "" : keyword.trim();
        if (kw.isEmpty()) {
            searchStatusLabel.setText("请输入关键词");
            return;
        }
        if (biliCookie == null || biliCookie.isBlank()) {
            searchStatusLabel.setText("未登录 B 站：请先在「设置 → 账号管理」登录后再搜索");
            return;
        }
        if (searching) return;                       // 防连点重复请求
        final int token = ++searchToken;
        searching = true;
        setSearchBusy(true);
        searchStatusLabel.setText("正在搜索「" + kw + "」...");
        // 结果区先挂一行载入动画，比一片空白更像"在干活"
        searchResultsBox.getChildren().setAll(createListLoadingRow("正在搜索「" + kw + "」…"));
        searchResults.clear();
        rebuildSearchHistory();                      // 搜索中先收起历史
        new Thread(() -> {
            try {
                List<FavVideo> list = searchBiliVideos(kw, 30);
                javafx.application.Platform.runLater(() -> {
                    if (token != searchToken) return;
                    searching = false;
                    setSearchBusy(false);
                    searchResults.clear();
                    searchResults.addAll(list);
                    renderSearchResults();
                    searchStatusLabel.setText(list.isEmpty()
                            ? "没有找到与「" + kw + "」相关的视频"
                            : "共 " + list.size() + " 个结果");
                    if (!list.isEmpty()) addSearchHistory(kw);
                });
            } catch (Exception ex) {
                javafx.application.Platform.runLater(() -> {
                    if (token != searchToken) return;
                    searching = false;
                    setSearchBusy(false);
                    searchResultsBox.getChildren().clear();
                    rebuildSearchHistory();
                    searchStatusLabel.setText("搜索失败：" + ex.getMessage());
                });
            }
        }, "bili-search").start();
    }

    /** 搜索忙碌态：按钮禁用并显示「搜索中…」；输入框保持可编辑，方便马上改词 */
    private void setSearchBusy(boolean busy) {
        if (searchBtnRef != null) {
            searchBtnRef.setDisable(busy);
            searchBtnRef.setText(busy ? "搜索中…" : "搜索");
        }
    }

    /** 记一条搜索历史：去重、置顶、最多 10 条并落盘 */
    private void addSearchHistory(String kw) {
        if (kw == null || kw.isBlank()) return;
        searchHistory.remove(kw);
        searchHistory.add(0, kw);
        while (searchHistory.size() > 10) searchHistory.remove(searchHistory.size() - 1);
        saveSettings();
        rebuildSearchHistory();
    }

    /** 最近搜索词条：仅在没有结果且不在搜索中时显示，点一条直接再搜 */
    private void rebuildSearchHistory() {
        if (searchHistoryBox == null) return;
        searchHistoryBox.getChildren().clear();
        boolean show = !searching && searchResults.isEmpty() && !searchHistory.isEmpty();
        searchHistoryBox.setVisible(show);
        searchHistoryBox.setManaged(show);
        if (!show) return;

        Label tip = new Label("最近搜索");
        tip.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        searchHistoryBox.getChildren().add(tip);
        for (String kw : new ArrayList<>(searchHistory)) {
            searchHistoryBox.getChildren().add(createHistoryChip(kw));
        }
        Label clear = new Label("清空");
        clear.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;-fx-cursor:hand;");
        clear.setPadding(new Insets(4, 6, 4, 6));
        clear.setOnMouseEntered(e -> clear.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;-fx-cursor:hand;"));
        clear.setOnMouseExited(e -> clear.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;-fx-cursor:hand;"));
        clear.setOnMouseClicked(e -> {
            searchHistory.clear();
            saveSettings();
            rebuildSearchHistory();
        });
        searchHistoryBox.getChildren().add(clear);
    }

    /** 历史词胶囊：hover 加一层淡底色，点了回填输入框并搜索 */
    private Label createHistoryChip(String kw) {
        Label chip = new Label(kw);
        String base = "-fx-font-size:12px;-fx-background-radius:12;-fx-padding:4 12;-fx-cursor:hand;";
        chip.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-background-color:" + rgba(C_PRIMARY, 0.08) + ";" + base);
        chip.setOnMouseEntered(e -> chip.setStyle("-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-color:" + rgba(C_PRIMARY, 0.16) + ";" + base));
        chip.setOnMouseExited(e -> chip.setStyle("-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-color:" + rgba(C_PRIMARY, 0.08) + ";" + base));
        chip.setOnMouseClicked(e -> {
            if (searchField != null) searchField.setText(kw);
            doSearch(kw);
        });
        return chip;
    }

    private void renderSearchResults() {
        if (searchResultsBox == null) return;
        searchResultsBox.getChildren().clear();
        for (FavVideo v : searchResults) {
            searchResultsBox.getChildren().add(createSearchResultRow(v));
        }
        if (!searchResults.isEmpty()) {
            animateListRowsIn(searchResultsBox);   // 行错峰淡入，结果"浮"出来
        }
        rebuildSearchHistory();                    // 有结果时收起历史，没有时再露出
    }

    /** 搜索结果行：hover 浮框、左竖条、选中态都跟歌单页行保持一致 */
    private HBox createSearchResultRow(FavVideo video) {
        Label title = new Label(resolveTitle(video.bvid, video.title));
        title.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;");
        title.setTextOverrun(OverrunStyle.ELLIPSIS);
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);

        String up = (video.upName == null || video.upName.isBlank()) ? "未知歌手" : video.upName;
        Label sub = new Label(up + "  ·  " + video.durationStr());
        sub.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");

        VBox info = new VBox(2, title, sub);
        info.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(info, Priority.ALWAYS);

        Region leftBar = new Region();
        leftBar.setPrefSize(3, 28);
        leftBar.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:2;");
        leftBar.setVisible(false);
        leftBar.setMouseTransparent(true);
        HBox.setMargin(leftBar, new Insets(0, 6, 0, 0));

        HBox row = new HBox(8, leftBar, info);
        row.setPadding(new Insets(6, 10, 6, 6));
        row.setAlignment(Pos.CENTER_LEFT);

        StackPane cell = new StackPane(row);
        cell.setPadding(new Insets(0));

        // 与歌单页同一套 hover 浮框：淡蓝底 + 细边框，从右下轻轻滑入
        StackPane hoverFrame = new StackPane();
        hoverFrame.setMinSize(0, 0);
        hoverFrame.setMaxSize(Double.MAX_VALUE, Double.MAX_VALUE);
        hoverFrame.setBackground(new Background(
                new BackgroundFill(Color.web(C_PRIMARY, 0.10), new CornerRadii(6), Insets.EMPTY)));
        hoverFrame.setBorder(new Border(
                new BorderStroke(Color.web(C_PRIMARY, 0.40), BorderStrokeStyle.SOLID, new CornerRadii(6), new BorderWidths(1))));
        hoverFrame.setOpacity(0);
        hoverFrame.setTranslateX(4);
        hoverFrame.setTranslateY(4);
        hoverFrame.setMouseTransparent(true);
        cell.getChildren().add(hoverFrame);

        HBox wrapper = new HBox(cell);
        HBox.setHgrow(cell, Priority.ALWAYS);
        wrapper.setAlignment(Pos.CENTER_LEFT);
        wrapper.getProperties().put("leftBar", leftBar);
        wrapper.getProperties().put("bvid", video.bvid);
        wrapper.getProperties().put("titleLabel", title);
        updateRowSelection(wrapper, video.bvid.equals(currentBvid));

        wrapper.setOnMouseEntered(e -> {
            if (wrapper.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
            Timeline in = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(hoverFrame.opacityProperty(), hoverFrame.getOpacity()),
                            new KeyValue(hoverFrame.translateXProperty(), hoverFrame.getTranslateX()),
                            new KeyValue(hoverFrame.translateYProperty(), hoverFrame.getTranslateY())),
                    new KeyFrame(Duration.millis(150),
                            new KeyValue(hoverFrame.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateXProperty(), 0.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateYProperty(), 0.0, Interpolator.EASE_OUT)));
            wrapper.getProperties().put("hoverTL", in);
            in.play();
        });
        wrapper.setOnMouseExited(e -> {
            if (wrapper.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
            Timeline out = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(hoverFrame.opacityProperty(), hoverFrame.getOpacity()),
                            new KeyValue(hoverFrame.translateXProperty(), hoverFrame.getTranslateX()),
                            new KeyValue(hoverFrame.translateYProperty(), hoverFrame.getTranslateY())),
                    new KeyFrame(Duration.millis(220),
                            new KeyValue(hoverFrame.opacityProperty(), 0.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateXProperty(), 4.0, Interpolator.EASE_OUT),
                            new KeyValue(hoverFrame.translateYProperty(), 4.0, Interpolator.EASE_OUT)));
            wrapper.getProperties().put("hoverTL", out);
            out.setOnFinished(ev -> hoverFrame.setOpacity(0));
            out.play();
        });
        wrapper.setOnMouseClicked(e -> {
            if (e.getButton() != javafx.scene.input.MouseButton.PRIMARY) return;
            // 用快照绑定连播队列：之后重新搜索会清空 searchResults，不能把正在播放的队列一起改掉
            startPlaybackFromRow(video, new ArrayList<>(searchResults));
        });
        return wrapper;
    }

    private void refreshSearchSelection() {
        if (searchResultsBox == null) return;
        for (var node : searchResultsBox.getChildren()) {
            if (node instanceof HBox row) {
                Object bvid = row.getProperties().get("bvid");
                updateRowSelection(row, currentBvid != null && currentBvid.equals(bvid));
            }
        }
    }

    /** 调用 B 站视频搜索接口（WBI 签名），返回结果列表 */
    private List<FavVideo> searchBiliVideos(String keyword, int pageSize) throws Exception {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("search_type", "video");
        params.put("keyword", keyword);
        params.put("page", "1");
        params.put("page_size", String.valueOf(pageSize));
        params.put("order", "totalrank");
        // wbiSign 内部按 key 排序并用原始值签名，发送前再把值做 URL 编码
        String signed = BiliAudioFetcher.wbiSign(params);
        String urlStr = "https://api.bilibili.com/x/web-interface/wbi/search/type?"
                + encodeQueryValues(signed);

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(20_000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36");
        conn.setRequestProperty("Referer", "https://www.bilibili.com/");
        if (biliCookie != null && !biliCookie.isBlank()) conn.setRequestProperty("Cookie", biliCookie);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } finally {
            conn.disconnect();
        }
        String body = sb.toString();

        java.util.regex.Matcher cm = Pattern.compile("\"code\"\\s*:\\s*(-?\\d+)").matcher(body);
        int code = cm.find() ? Integer.parseInt(cm.group(1)) : -1;
        if (code != 0) {
            String msg = extractJsonStr(body, "message");
            String text = "code=" + code + (msg != null && !msg.isEmpty() ? " " + msg : "");
            if (code == -352 || code == -412) text += "（被风控拦截，请重新登录后重试）";
            throw new RuntimeException(text);
        }

        List<FavVideo> out = new ArrayList<>();
        // 每个条目以 {"type":"video" 开头。注意 author 字段在 bvid 之前，按 bvid 切分会把作者串到下一首，
        // 所以这里按条目边界切分再各自取字段。
        java.util.regex.Matcher tm = Pattern.compile("\\{\\s*\"type\"\\s*:\\s*\"video\"").matcher(body);
        List<Integer> starts = new ArrayList<>();
        while (tm.find()) starts.add(tm.start());
        for (int i = 0; i < starts.size() && out.size() < pageSize; i++) {
            int s = starts.get(i);
            int e = (i + 1 < starts.size()) ? starts.get(i + 1) : body.length();
            String chunk = body.substring(s, e);
            String bvid = extractJsonStr(chunk, "bvid");
            if (bvid == null || !bvid.startsWith("BV")) continue;
            String title = stripSearchHtml(extractJsonStr(chunk, "title"));
            String author = stripSearchHtml(extractJsonStr(chunk, "author"));
            String durStr = extractJsonStr(chunk, "duration");
            int sec = durStr != null ? parseSearchDuration(durStr) : extractJsonInt(chunk, "duration");
            out.add(new FavVideo(bvid, title, author, sec));
        }
        return out;
    }

    /** 把 query string 的值做 URL 编码（key 与 w_rid 保持不变） */
    private static String encodeQueryValues(String query) {
        StringBuilder sb = new StringBuilder();
        for (String kv : query.split("&")) {
            if (kv.isEmpty()) continue;
            int eq = kv.indexOf('=');
            String k = eq < 0 ? kv : kv.substring(0, eq);
            String v = eq < 0 ? "" : kv.substring(eq + 1);
            if (sb.length() > 0) sb.append('&');
            sb.append(k).append('=')
                    .append(java.net.URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return sb.toString();
    }

    /** 搜索结果标题带 <em class="keyword"> 高亮标签，这里去掉标签并还原实体 */
    private static String stripSearchHtml(String s) {
        if (s == null) return "";
        // 接口会把 < > 转成 u003c / u003e 形式的 Unicode 转义，先还原成字符
        String t = decodeUnicodeEscapes(s);
        // 再还原实体、最后去标签：接口有时返回 &lt;em ...&gt; 形式，
        // 顺序反了会先把实体解码成标签文字，导致标题里露出 <em class="keyword"> 代码
        t = t.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#39;", "'").replace("&#x27;", "'")
                .replace("&nbsp;", " ");
        t = t.replaceAll("<[^>]+>", "");
        t = t.replaceAll("&#x?[0-9a-fA-F]+;", "");   // 残留的数字实体直接去掉，避免露出代码
        t = t.replace("&amp;", "&");
        return t.trim();
    }

    /** 还原 JSON/JS 风格的 Unicode 转义（反斜杠 + u + 4 位十六进制） */
    private static String decodeUnicodeEscapes(String s) {
        if (s == null || s.indexOf('\\') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 5 < s.length()
                    && (s.charAt(i + 1) == 'u' || s.charAt(i + 1) == 'U')) {
                try {
                    sb.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                    i += 5;
                    continue;
                } catch (NumberFormatException ignored) {
                    // 不是合法转义，原样输出
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static int parseSearchDuration(String s) {
        if (s == null || s.isEmpty()) return 0;
        String[] p = s.split(":");
        try {
            if (p.length == 2) return Integer.parseInt(p[0].trim()) * 60 + Integer.parseInt(p[1].trim());
            if (p.length == 3) return Integer.parseInt(p[0].trim()) * 3600
                    + Integer.parseInt(p[1].trim()) * 60 + Integer.parseInt(p[2].trim());
        } catch (Exception ignored) {}
        return 0;
    }

    private static int extractJsonInt(String json, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    /** #RRGGBB → rgba(r,g,b,a) 字符串，供内联样式使用 */
    private static String rgba(String hex, double a) {
        Color c = Color.web(hex);
        return String.format("rgba(%d,%d,%d,%.2f)",
                (int) Math.round(c.getRed() * 255),
                (int) Math.round(c.getGreen() * 255),
                (int) Math.round(c.getBlue() * 255), a);
    }

    /**
     * 让 ScrollPane 支持鼠标滚轮平滑滚动：拦截默认滚动，逐帧把 vvalue 缓动逼近目标位置。
     * 连续滚动时只更新目标、不重启动画，所以手感是连续带惯性的，不会每次滚轮都"顿一下"。
     * 收尾会精确落到 0/1，不影响原有的滚动到底懒加载监听。
     */
    private void attachSmoothVerticalScroll(ScrollPane scroll) {
        final double[] target = {scroll.getVvalue()};
        final Timeline[] anim = {null};
        // 用捕获阶段过滤器拦截，抢在 ScrollPane 自身默认滚动处理器之前执行并 consume；
        // 否则默认滚动会先「跳一格」，再叠加我们的动画，呈现生硬跳变。拦截后完全由动画缓动驱动。
        scroll.addEventFilter(ScrollEvent.SCROLL, (ScrollEvent e) -> {
            if (e.getDeltaY() == 0) return;
            // 嵌套滚动区：事件来自更内层的 ScrollPane 时让给它处理，
            // 否则外层在捕获阶段 consume 掉，内层列表就滚不动了
            if (isInsideNestedScrollPane(e.getTarget(), scroll)) return;
            // 按「一次滚轮滚动的行数」计算位移，而非固定 vvalue 比例：
            // 系统给的滚动量 deltaY 已包含其设定的滚轮行数（以像素计），换算成 vvalue 增量后，
            // 不论列表长短，一次滚轮滚过的行数都一致，不再出现短列表猛跳、长列表几乎不动。
            double viewport = scroll.getViewportBounds().getHeight();
            double contentH = scroll.getContent().getLayoutBounds().getHeight();
            double range = contentH - viewport;
            if (range <= 1) return;                  // 内容未超出视口，无需滚动
            e.consume();                              // 捕获阶段拦截默认滚动，改由动画驱动
            boolean running = anim[0] != null && anim[0].getStatus() == Animation.Status.RUNNING;
            // 动画没在跑时用当前值重新对齐目标：拖动过滚动条后，目标不会残留旧位置导致跳变
            if (!running) target[0] = scroll.getVvalue();
            target[0] = Math.max(0.0, Math.min(1.0, target[0] - e.getDeltaY() / range));
            if (running) return;                      // 已在缓动中：只累加目标，等它自己追上来
            Timeline tl = new Timeline(new KeyFrame(Duration.millis(16), ev -> {
                double diff = target[0] - scroll.getVvalue();
                if (Math.abs(diff) < 0.0012) {        // 收尾：精确落到目标（到底=1，可触发懒加载）
                    scroll.setVvalue(target[0]);
                    anim[0].stop();
                    return;
                }
                // 每帧逼近 26%：起步轻快、末端自然减速，接近系统滚动的惯性手感
                scroll.setVvalue(scroll.getVvalue() + diff * 0.26);
            }));
            tl.setCycleCount(Animation.INDEFINITE);
            anim[0] = tl;
            tl.play();
        });
    }

    /** 事件目标是否位于 outer 内部更深一层的 ScrollPane 里（嵌套列表的滚轮要交给内层） */
    private static boolean isInsideNestedScrollPane(Object target, ScrollPane outer) {
        if (!(target instanceof Node n)) return false;
        for (Node p = n; p != null && p != outer; p = p.getParent()) {
            if (p instanceof ScrollPane) return true;
        }
        return false;
    }

    /**
     * 滚动条自动淡入淡出：静止时保持半透明、不抢视线，鼠标移进滚动区域才淡入到完全可见。
     * 底层 ScrollBar 由 skin 创建，所以 skin 就绪后再绑定一次不透明度。
     */
    private void attachScrollbarAutoFade(ScrollPane scroll) {
        DoubleProperty barOpacity = new SimpleDoubleProperty(0.45);
        Runnable bindBars = () -> {
            for (Node n : scroll.lookupAll(".scroll-bar")) {
                if (!(n instanceof ScrollBar sb)) continue;
                if (sb.getOrientation() != Orientation.VERTICAL) continue;
                if (sb.getProperties().containsKey("autoFade")) continue;   // 避免重复绑定
                sb.getProperties().put("autoFade", Boolean.TRUE);
                sb.opacityProperty().bind(barOpacity);
            }
        };
        Runnable ensureBind = () -> Platform.runLater(bindBars);
        if (scroll.getSkin() != null) ensureBind.run();
        scroll.skinProperty().addListener((o, ov, nv) -> { if (nv != null) ensureBind.run(); });

        Timeline fade = new Timeline();
        scroll.addEventHandler(MouseEvent.MOUSE_ENTERED, e -> fadeTo(fade, barOpacity, 1.0, 150));
        scroll.addEventHandler(MouseEvent.MOUSE_EXITED, e -> fadeTo(fade, barOpacity, 0.45, 320));
    }

    /** 复用同一条 Timeline 改关键帧，避免鼠标反复移入移出时不断新建动画对象 */
    private static void fadeTo(Timeline tl, DoubleProperty prop, double value, int ms) {
        tl.stop();
        tl.getKeyFrames().setAll(new KeyFrame(Duration.millis(ms),
                new KeyValue(prop, value, Interpolator.EASE_OUT)));
        tl.play();
    }

    /**
     * 载入动画：主题色圆弧绕一圈浅色轨道匀速旋转。
     * 只改绘制变换、不触发布局；显隐与启停统一走 setSpinnerActive。
     */
    private StackPane createRingSpinner(double size) {
        double stroke = 2.0;
        double r = Math.max(3, size / 2 - stroke);
        Circle track = new Circle(r, Color.TRANSPARENT);
        track.setStroke(Color.web(C_PRIMARY, 0.16));
        track.setStrokeWidth(stroke);

        Circle arc = new Circle(r, Color.TRANSPARENT);
        arc.setStroke(Color.web(C_PRIMARY));
        arc.setStrokeWidth(stroke);
        arc.setStrokeLineCap(StrokeLineCap.ROUND);
        double circumference = 2 * Math.PI * r;
        // 虚线段 ≈ 1/4 圈，其余留空：转起来就是一个缺口圆环
        arc.getStrokeDashArray().setAll(circumference * 0.26, circumference * 0.74);
        arc.setRotate(-90);                       // 从正上方起步，视觉更自然
        RotateTransition rt = new RotateTransition(Duration.millis(850), arc);
        rt.setByAngle(360);
        rt.setInterpolator(Interpolator.LINEAR);
        rt.setCycleCount(Animation.INDEFINITE);

        StackPane box = new StackPane(track, arc);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        box.setOpacity(0);
        box.setVisible(false);
        box.setManaged(false);
        box.getProperties().put("spin", rt);
        return box;
    }

    /** 启停载入动画：显示时淡入并开始旋转；隐藏时淡出后再收起（不占布局） */
    private void setSpinnerActive(Node spinner, boolean on) {
        if (spinner == null) return;
        Object spin = spinner.getProperties().get("spin");
        if (on) {
            spinner.setVisible(true);
            spinner.setManaged(true);
            if (spin instanceof RotateTransition rt) rt.play();
            FadeTransition ft = new FadeTransition(Duration.millis(140), spinner);
            ft.setToValue(1.0);
            ft.play();
        } else {
            if (spin instanceof RotateTransition rt) rt.stop();
            FadeTransition ft = new FadeTransition(Duration.millis(160), spinner);
            ft.setToValue(0.0);
            ft.setOnFinished(e -> { spinner.setVisible(false); spinner.setManaged(false); });
            ft.play();
        }
    }

    /** 列表「载入中」占位行：旋转圆环 + 提示文字（纯视觉占位，不参与列表业务数据） */
    private HBox createListLoadingRow(String text) {
        StackPane spinner = createRingSpinner(14);
        setSpinnerActive(spinner, true);
        Label tip = new Label(text);
        tip.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
        HBox row = new HBox(10, spinner, tip);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(12, 6, 12, 6));
        // 占位行被移除（列表重建）时停掉旋转，避免动画一直持有已废弃节点
        row.parentProperty().addListener((o, ov, nv) -> { if (nv == null) setSpinnerActive(spinner, false); });
        return row;
    }

    /** 列表行错峰淡入 + 轻微上浮：载入/刷新时逐行冒出，而不是整屏内容一次性弹出 */
    private void animateListRowsIn(VBox box) {
        int i = 0;
        for (Node n : box.getChildren()) {
            n.setOpacity(0);
            n.setTranslateY(16);
            Timeline tl = new Timeline(new KeyFrame(Duration.millis(300),
                    new KeyValue(n.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                    new KeyValue(n.translateYProperty(), 0.0, Interpolator.EASE_BOTH)));
            tl.setDelay(Duration.millis(Math.min(i++, 12) * 26));   // 前 12 行错峰，其余同时进场，避免长列表拖太久
            tl.play();
        }
    }

    // ===== 滚动列表：上下边缘渐隐 =====
    private static final double EDGE_FADE_H = 24;

    /**
     * 给滚动列表加「上下淡入淡出」：把滚动区包进 StackPane，上下各叠一层与底色同色的渐变遮罩。
     * 遮罩鼠标穿透、不影响滚动与点击；滚到顶/底时对应一侧的遮罩淡出，内容不会被硬生生切断。
     * fadeColor 传列表背后的底色（卡片白 / 右侧淡蓝等），渐变到该色的 0 透明版——直接用 transparent 会泛灰。
     */
    private StackPane wrapWithEdgeFade(ScrollPane scroll, String fadeColor) {
        Region topFade = createEdgeFadeLayer(fadeColor, true);
        Region bottomFade = createEdgeFadeLayer(fadeColor, false);
        StackPane wrap = new StackPane(scroll, topFade, bottomFade);
        StackPane.setAlignment(topFade, Pos.TOP_CENTER);
        StackPane.setAlignment(bottomFade, Pos.BOTTOM_CENTER);

        Runnable sync = () -> {
            Node content = scroll.getContent();
            double viewport = scroll.getViewportBounds().getHeight();
            double contentH = content == null ? 0 : content.getLayoutBounds().getHeight();
            boolean scrollable = viewport > 1 && contentH - viewport > 1;   // 内容不足一屏时不显示渐隐，免得把仅有的内容压暗
            boolean atTop = !scrollable || scroll.getVvalue() <= 0.003;
            boolean atBottom = !scrollable || scroll.getVvalue() >= 0.997;
            setEdgeFadeShown(topFade, scrollable && !atTop);
            setEdgeFadeShown(bottomFade, scrollable && !atBottom);
        };
        scroll.vvalueProperty().addListener((o, ov, nv) -> sync.run());
        scroll.viewportBoundsProperty().addListener((o, ov, nv) -> sync.run());
        if (scroll.getContent() != null) {
            scroll.getContent().layoutBoundsProperty().addListener((o, ov, nv) -> sync.run());
        }
        // 列表重新填充（换内容节点）后要重新挂尺寸监听，否则遮罩不跟随内容高度
        scroll.contentProperty().addListener((o, ov, nv) -> {
            if (nv != null) nv.layoutBoundsProperty().addListener((a, b, c) -> sync.run());
            sync.run();
        });
        Platform.runLater(sync);
        return wrap;
    }

    /** 渐隐层：从列表底色渐变到同色的全透明版，高度固定，鼠标穿透 */
    private Region createEdgeFadeLayer(String color, boolean top) {
        Region r = new Region();
        r.setMouseTransparent(true);
        r.setMinHeight(EDGE_FADE_H);
        r.setPrefHeight(EDGE_FADE_H);
        r.setMaxHeight(EDGE_FADE_H);
        r.setOpacity(0);
        r.setStyle("-fx-background-color: linear-gradient(to " + (top ? "bottom" : "top")
                + ", " + rgba(color, 1.0) + ", " + rgba(color, 0.0) + ");");
        return r;
    }

    /** 渐隐层显隐：短淡入淡出，避免滚到顶/底时遮罩"啪"地消失 */
    private void setEdgeFadeShown(Region layer, boolean on) {
        double target = on ? 1.0 : 0.0;
        if (Math.abs(layer.getOpacity() - target) < 0.01) return;
        Timeline tl = (Timeline) layer.getProperties().get("edgeFadeTL");
        if (tl == null) {
            tl = new Timeline();
            layer.getProperties().put("edgeFadeTL", tl);
        }
        fadeTo(tl, layer.opacityProperty(), target, 220);
    }

    /**
     * 列表右下角的「回到顶部」按钮：滚动离开顶部后淡入，点一下缓动滚回顶部。
     * 挂在 wrapWithEdgeFade 的 StackPane 上（覆盖层），不占列表布局空间。
     */
    private void attachBackToTop(StackPane wrap, ScrollPane scroll) {
        if (wrap == null || scroll == null) return;
        Button top = new Button("↑");
        top.setMinSize(32, 32);
        top.setPrefSize(32, 32);
        top.setMaxSize(32, 32);
        top.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.92) + ";-fx-text-fill:white;"
                + "-fx-font-size:15px;-fx-background-radius:16;-fx-padding:0;-fx-cursor:hand;");
        top.setEffect(new DropShadow(10, 0, 3, Color.web(C_PRIMARY, 0.30)));
        top.setOpacity(0);
        top.setScaleX(0.8);
        top.setScaleY(0.8);
        top.setVisible(false);
        attachButtonFx(top);
        StackPane.setAlignment(top, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(top, new Insets(0, 20, 10, 0));   // 右侧留出滚动条宽度，避免压住滑块
        wrap.getChildren().add(top);

        final boolean[] shown = {false};
        Runnable sync = () -> {
            Node content = scroll.getContent();
            double viewport = scroll.getViewportBounds().getHeight();
            double contentH = content == null ? 0 : content.getLayoutBounds().getHeight();
            boolean canScroll = viewport > 1 && contentH - viewport > 1;
            boolean show = canScroll && scroll.getVvalue() > 0.03;
            if (show == shown[0]) return;
            shown[0] = show;
            Timeline tl = (Timeline) top.getProperties().get("backTopShowTL");
            if (tl != null) tl.stop();
            if (show) {
                top.setVisible(true);
                Timeline in = new Timeline(new KeyFrame(Duration.millis(180),
                        new KeyValue(top.opacityProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(top.scaleXProperty(), 1.0, Interpolator.EASE_OUT),
                        new KeyValue(top.scaleYProperty(), 1.0, Interpolator.EASE_OUT)));
                top.getProperties().put("backTopShowTL", in);
                in.play();
            } else {
                Timeline out = new Timeline(new KeyFrame(Duration.millis(160),
                        new KeyValue(top.opacityProperty(), 0.0, Interpolator.EASE_OUT),
                        new KeyValue(top.scaleXProperty(), 0.8, Interpolator.EASE_OUT),
                        new KeyValue(top.scaleYProperty(), 0.8, Interpolator.EASE_OUT)));
                out.setOnFinished(e -> top.setVisible(false));
                top.getProperties().put("backTopShowTL", out);
                out.play();
            }
        };
        scroll.vvalueProperty().addListener((o, ov, nv) -> sync.run());
        scroll.viewportBoundsProperty().addListener((o, ov, nv) -> sync.run());
        if (scroll.getContent() != null) {
            scroll.getContent().layoutBoundsProperty().addListener((o, ov, nv) -> sync.run());
        }
        scroll.contentProperty().addListener((o, ov, nv) -> {
            if (nv != null) nv.layoutBoundsProperty().addListener((a, b, c) -> sync.run());
            sync.run();
        });

        top.setOnAction(e -> {
            Timeline old = (Timeline) scroll.getProperties().get("backTopScrollTL");
            if (old != null) old.stop();
            // 缓动滚回顶部，和其它滚动动画同一手感
            Timeline anim = new Timeline(new KeyFrame(Duration.millis(420),
                    new KeyValue(scroll.vvalueProperty(), 0.0, Interpolator.EASE_BOTH)));
            scroll.getProperties().put("backTopScrollTL", anim);
            anim.play();
        });
    }

    private void styleCircleBtn(Button btn, boolean primary, int size) {
        btn.setMinWidth(size); btn.setMaxWidth(size); btn.setMinHeight(size); btn.setMaxHeight(size);
        if (primary)
            btn.setStyle(String.format("-fx-background-color:%s;-fx-text-fill:white;-fx-font-size:18px;-fx-background-radius:50%%;-fx-cursor:hand;", C_PRIMARY));
        else
            btn.setStyle(String.format("-fx-background-color:%s;-fx-text-fill:%s;-fx-font-size:15px;-fx-background-radius:50%%;-fx-cursor:hand;", C_BTN_BG, C_PRIMARY));
    }

    private void styleWindowButton(Button btn, int fontSize) {
        btn.setMinWidth(WIN_BTN_SIZE); btn.setMaxWidth(WIN_BTN_SIZE); btn.setMinHeight(WIN_BTN_SIZE); btn.setMaxHeight(WIN_BTN_SIZE);
        String base = String.format("-fx-background-color:transparent;-fx-text-fill:white;-fx-font-size:%dpx;-fx-font-weight:300;-fx-padding:0;-fx-alignment:center;-fx-cursor:hand;-fx-background-radius:50%%;", fontSize);
        btn.setStyle(base);
        String hover = String.format("-fx-background-color:rgba(255,255,255,0.15);-fx-text-fill:white;-fx-font-size:%dpx;-fx-font-weight:300;-fx-padding:0;-fx-alignment:center;-fx-cursor:hand;-fx-background-radius:50%%;", fontSize);
        // 原来 hover 直接 setStyle 整串替换，是硬切；改为背景色透明度渐变，观感与顶部导航一致。
        // 关闭按钮额外走红色（与 hover 态区分），同样用渐变。
        final boolean isClose = "×".equals(btn.getText());
        final ObjectProperty<Color> bg = new SimpleObjectProperty<>(Color.TRANSPARENT);
        btn.setBackground(new Background(new BackgroundFill(bg.get(), new CornerRadii(50), Insets.EMPTY)));
        Timeline fade = new Timeline();
        fade.setCycleCount(1);
        btn.setOnMouseEntered(e -> {
            fade.getKeyFrames().setAll(new KeyFrame(Duration.millis(160),
                    new KeyValue(bg, isClose ? themeColor("dangerClose", 0.85) : Color.web(theme("white"), 0.15), Interpolator.EASE_OUT)));
            fade.play();
        });
        btn.setOnMouseExited(e -> {
            fade.getKeyFrames().setAll(new KeyFrame(Duration.millis(220),
                    new KeyValue(bg, Color.TRANSPARENT, Interpolator.EASE_OUT)));
            fade.play();
        });
        // 按下轻微缩小，补上 press 反馈
        btn.setOnMousePressed(e -> animateScale(btn, 0.9, 70));
        btn.setOnMouseReleased(e -> animateScale(btn, 1.0, 90));
    }

    private void setupTitleBarInteraction(Stage stage, BorderPane bar) {
        bar.setOnMouseMoved(e -> {
            double x = e.getX(), y = e.getY(), w = bar.getWidth();
            if (y <= EDGE && x <= EDGE) bar.setCursor(Cursor.NW_RESIZE);
            else if (y <= EDGE && x >= w - EDGE) bar.setCursor(Cursor.NE_RESIZE);
            else if (y <= EDGE) bar.setCursor(Cursor.V_RESIZE);
            else if (isInteractive(e.getPickResult().getIntersectedNode())) bar.setCursor(null);
            else bar.setCursor(Cursor.DEFAULT);
        });
        bar.setOnMousePressed(e -> {
            double x = e.getX(), y = e.getY(), w = bar.getWidth();
            if (isInteractive(e.getPickResult().getIntersectedNode())) { titleBarMode = ""; return; }
            if (y <= EDGE && x <= EDGE) {
                titleBarMode = "topleft"; bar.setCursor(Cursor.NW_RESIZE);
                rs[0] = e.getScreenX(); rs[1] = e.getScreenY(); ss[0] = stage.getWidth(); ss[1] = stage.getHeight(); sp[0] = stage.getX(); sp[1] = stage.getY();
            } else if (y <= EDGE && x >= w - EDGE) {
                titleBarMode = "topright"; bar.setCursor(Cursor.NE_RESIZE);
                rs[0] = e.getScreenX(); rs[1] = e.getScreenY(); ss[0] = stage.getWidth(); ss[1] = stage.getHeight(); sp[1] = stage.getY();
            } else if (y <= EDGE) {
                titleBarMode = "top"; bar.setCursor(Cursor.V_RESIZE);
                rs[1] = e.getScreenY(); ss[1] = stage.getHeight(); sp[1] = stage.getY();
            } else {
                titleBarMode = "move"; bar.setCursor(Cursor.DEFAULT);
                dragOffset[0] = e.getScreenX() - stage.getX(); dragOffset[1] = e.getScreenY() - stage.getY();
            }
        });
        bar.setOnMouseDragged(e -> {
            double mx = e.getScreenX(), my = e.getScreenY();
            switch (titleBarMode) {
                case "topleft":
                    double nwl = Math.max(MIN_W, ss[0] - (mx - rs[0])); double nhl = Math.max(MIN_H, ss[1] - (my - rs[1]));
                    stage.setX(sp[0] + (ss[0] - nwl)); stage.setY(sp[1] + (ss[1] - nhl)); stage.setWidth(nwl); stage.setHeight(nhl); break;
                case "topright":
                    double nwr = Math.max(MIN_W, ss[0] + (mx - rs[0])); double nhr = Math.max(MIN_H, ss[1] - (my - rs[1]));
                    // 右上角：右边缘固定，左边缘随之移动（保持底边固定）
                    stage.setX(sp[0] + ss[0] - nwr); stage.setY(sp[1] + (ss[1] - nhr)); stage.setWidth(nwr); stage.setHeight(nhr); break;
                case "top":
                    double bY = sp[1] + ss[1]; double nY = my - SHADOW_M; double nh = bY - nY;
                    if (nh < MIN_H) { nY = bY - MIN_H; nh = MIN_H; } stage.setY(nY); stage.setHeight(nh); break;
                case "move":
                    stage.setX(mx - dragOffset[0]); stage.setY(my - dragOffset[1]); break;
            }
        });
        bar.setOnMouseReleased(e -> { titleBarMode = ""; bar.setCursor(Cursor.DEFAULT); });
    }

    private void setupEdgeResize(Stage stage, Region root, Pane titleBar) {
        root.addEventFilter(MouseEvent.MOUSE_MOVED, e -> {
            if (e.getY() <= titleBar.getHeight()) {
                if (isInteractive(e.getPickResult().getIntersectedNode())) root.setCursor(null);
                else root.setCursor(Cursor.DEFAULT);
                return;
            }
            String m = edgeAt5(e.getX(), e.getY(), root);
            switch (m) {
                case "left": case "right": root.setCursor(Cursor.H_RESIZE); break;
                case "bottom": root.setCursor(Cursor.V_RESIZE); break;
                case "bottomleft": root.setCursor(Cursor.SW_RESIZE); break;
                case "bottomright": root.setCursor(Cursor.SE_RESIZE); break;
                default:
                    if (isInteractive(e.getPickResult().getIntersectedNode())) root.setCursor(null);
                    else root.setCursor(Cursor.DEFAULT);
            }
        });
        root.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
            if (e.getY() <= titleBar.getHeight()) return;
            String m = edgeAt5(e.getX(), e.getY(), root);
            if (m.isEmpty()) return;
            rs[0] = e.getScreenX(); rs[1] = e.getScreenY(); ss[0] = stage.getWidth(); ss[1] = stage.getHeight(); sp[0] = stage.getX(); sp[1] = stage.getY();
            e.consume();
            switch (m) {
                case "left": titleBarMode = "edge-left"; break;
                case "right": titleBarMode = "edge-right"; break;
                case "bottom": titleBarMode = "edge-bottom"; break;
                case "bottomleft": titleBarMode = "edge-bottomleft"; break;
                case "bottomright": titleBarMode = "edge-bottomright"; break;
            }
        });
        root.addEventFilter(MouseEvent.MOUSE_DRAGGED, e -> {
            if (!titleBarMode.startsWith("edge-")) return;
            double mx = e.getScreenX(), my = e.getScreenY(), nw = ss[0], nh = ss[1], nx = sp[0], ny = sp[1];
            switch (titleBarMode) {
                case "edge-left": nw = Math.max(MIN_W, ss[0] - (mx - rs[0])); nx = sp[0] + (ss[0] - nw); break;
                case "edge-right": nw = Math.max(MIN_W, ss[0] + (mx - rs[0])); break;
                case "edge-bottom": nh = Math.max(MIN_H, ss[1] + (my - rs[1])); break;
                case "edge-bottomleft": nw = Math.max(MIN_W, ss[0] - (mx - rs[0])); nx = sp[0] + (ss[0] - nw); nh = Math.max(MIN_H, ss[1] + (my - rs[1])); break;
                case "edge-bottomright": nw = Math.max(MIN_W, ss[0] + (mx - rs[0])); nh = Math.max(MIN_H, ss[1] + (my - rs[1])); break;
            }
            stage.setX(nx); stage.setY(ny); stage.setWidth(nw); stage.setHeight(nh); root.layout(); e.consume();
        });
        root.addEventFilter(MouseEvent.MOUSE_RELEASED, e -> { if (titleBarMode.startsWith("edge-")) { titleBarMode = ""; e.consume(); } });
    }

    private String edgeAt5(double x, double y, Region root) {
        double w = root.getWidth(), h = root.getHeight();
        if (y >= h - EDGE && x <= EDGE) return "bottomleft";
        if (y >= h - EDGE && x >= w - EDGE) return "bottomright";
        if (x <= EDGE) return "left";
        if (x >= w - EDGE) return "right";
        if (y >= h - EDGE) return "bottom";
        return "";
    }

    // ==================== 设置页 ====================

    private HBox createSettingsPage() {
        HBox root = new HBox();
        // 透明：固定白底由 centerWhiteBg 提供，左侧淡蓝由 bgBlue 层提供
        root.setStyle("-fx-background-color:transparent;");

        VBox sidebar = settingsSidebarRef = createSettingsSidebar();
        sidebar.setMinWidth(180);
        sidebar.setMaxWidth(220);
        HBox.setHgrow(sidebar, Priority.NEVER);

        settingsContentArea = new StackPane();
        HBox.setHgrow(settingsContentArea, Priority.ALWAYS);
        // 透明：白底由底层 centerWhiteBg 提供（受白色底不透明度设置控制）
        settingsContentArea.setStyle("-fx-background-color:transparent;");
        // 右侧留 16px 间距：把滚动条从窗口右缘挪进来，避免点滚动条时触发边缘缩放（EDGE=10）
        settingsContentArea.setPadding(new Insets(0, 16, 0, 0));
        switchSettingsTab(currentSettingsTab);

        root.getChildren().addAll(sidebar, settingsContentArea);
        return root;
    }

    private VBox createSettingsSidebar() {
        settingsNavCells.clear();

        VBox sidebar = new VBox(4);
        // 透明：左侧淡蓝由常驻 bgBlue 层提供（切到设置页时停在此处）
        sidebar.setStyle("-fx-background-color:transparent;");
        sidebar.setPadding(new Insets(16, 8, 16, 12));

        String[] categories = {"播放设置", "歌词设置", "账号管理", "外观设置", "快捷键", "工具箱", "关于"};
        for (int i = 0; i < categories.length; i++) {
            sidebar.getChildren().add(createSettingsNavItem(categories[i], i));
        }

        Region flex = new Region();
        VBox.setVgrow(flex, Priority.ALWAYS);
        sidebar.getChildren().add(flex);

        return sidebar;
    }

    private StackPane createSettingsNavItem(String text, int index) {
        Label label = new Label(text);
        label.setFont(Font.font(Font.getDefault().getFamily(), index == 0 ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
        // 内联样式固定文字色，优先级高于任何 CSS，避免被意外覆盖成白色
        label.setStyle("-fx-text-fill:" + (index == 0 ? theme("selectedText") : C_TEXT) + ";");
        HBox.setHgrow(label, Priority.ALWAYS);

        Region leftBar = new Region();
        leftBar.setPrefSize(5, 6);           // 宽 5px、高 6px，圆角取半宽(2.5)即胶囊形
        leftBar.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:2.5;");
        leftBar.setOpacity(index == 0 ? 1 : 0);
        // 收起态保留 0.35 的高度而非 0：scaleY 以中心为轴，从中心横向展开比从一条线撑开自然
        leftBar.setScaleY(index == 0 ? 1 : 0.35);
        leftBar.setMouseTransparent(true);
        // 左边距压到 0，让加粗的竖条紧贴后面淡蓝背景的左边缘
        HBox.setMargin(leftBar, new Insets(0, 10, 0, 0));

        HBox row = new HBox(leftBar, label);
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPrefHeight(36);
        row.setMaxHeight(36);
        row.setPadding(new Insets(0, 10, 0, 0));

        // 选中态的淡蓝背景：单独一层，用 opacity 做淡入淡出（原先是 setStyle 硬切，无法过渡）
        // 底色改成「主题色轻染」：原来的 selectedBg 与侧栏淡蓝(rightBg)几乎同色，选中项看不出背景
        Region activeBg = new Region();
        activeBg.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.16) + ";-fx-background-radius:8;");
        activeBg.setOpacity(index == 0 ? 1 : 0);
        activeBg.setMouseTransparent(true);

        Region hoverBg = new Region();
        hoverBg.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-background-radius:8;");
        hoverBg.setOpacity(0);
        hoverBg.setMouseTransparent(true);

        StackPane cell = new StackPane(activeBg, hoverBg, row);
        cell.setCursor(Cursor.HAND);
        cell.getProperties().put("leftBar", leftBar);
        cell.getProperties().put("label", label);
        cell.getProperties().put("hoverBg", hoverBg);
        cell.getProperties().put("activeBg", activeBg);
        settingsNavCells.add(cell);

        cell.setOnMouseEntered(e -> {
            if (currentSettingsTab != index) {
                if (cell.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
                Timeline in = new Timeline(
                        new KeyFrame(Duration.ZERO,
                                new KeyValue(hoverBg.opacityProperty(), hoverBg.getOpacity())),
                        new KeyFrame(Duration.millis(170),
                                new KeyValue(hoverBg.opacityProperty(), 0.10, Interpolator.EASE_OUT)));
                cell.getProperties().put("hoverTL", in);
                in.play();
            }
        });
        cell.setOnMouseExited(e -> {
            if (currentSettingsTab != index) {
                if (cell.getProperties().get("hoverTL") instanceof Timeline prev) prev.stop();
                Timeline out = new Timeline(
                        new KeyFrame(Duration.ZERO,
                                new KeyValue(hoverBg.opacityProperty(), hoverBg.getOpacity())),
                        new KeyFrame(Duration.millis(240),
                                new KeyValue(hoverBg.opacityProperty(), 0.0, Interpolator.EASE_OUT)));
                cell.getProperties().put("hoverTL", out);
                out.play();
            }
        });
        cell.setOnMouseClicked(e -> switchSettingsTab(index));

        // 不做入场滑入/逐个淡入：设置页每次进入都会重建侧栏，
        // 动画重播会让整条选项栏（含背景块）又"动"一次，这里保持静态呈现。
        return cell;
    }

    private void applySettingsNavStyle(int index, boolean active) {
        StackPane cell = settingsNavCells.get(index);
        Region leftBar = (Region) cell.getProperties().get("leftBar");
        Label label = (Label) cell.getProperties().get("label");
        Region hoverBg = (Region) cell.getProperties().get("hoverBg");
        Region activeBg = (Region) cell.getProperties().get("activeBg");

        // 停掉上一次未播完的切换动画：快速连点时两条 Timeline 会同时写同一批属性，导致竖条抖动
        if (cell.getProperties().get("navAnim") instanceof Timeline running) running.stop();

        // 淡蓝背景淡入淡出 + 竖条从中心展开/收起：底色先到位，竖条稍慢一拍展开，层次更柔和
        Timeline anim = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(activeBg.opacityProperty(), activeBg.getOpacity()),
                        new KeyValue(leftBar.opacityProperty(), leftBar.getOpacity()),
                        new KeyValue(leftBar.scaleYProperty(), leftBar.getScaleY())),
                new KeyFrame(Duration.millis(200),
                        new KeyValue(activeBg.opacityProperty(), active ? 1.0 : 0.0, Interpolator.EASE_OUT),
                        new KeyValue(leftBar.opacityProperty(), active ? 1.0 : 0.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(300),
                        new KeyValue(leftBar.scaleYProperty(), active ? 1.0 : 0.35, Interpolator.EASE_BOTH)));
        cell.getProperties().put("navAnim", anim);
        anim.play();

        // 选中态：深蓝粗体文字 + 淡蓝底 + 左竖条区分；未选中深灰；清晰可读，不用白色
        label.setStyle("-fx-text-fill:" + (active ? theme("selectedText") : C_TEXT) + ";");
        label.setFont(Font.font(Font.getDefault().getFamily(), active ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
        if (!active) {
            hoverBg.setOpacity(0);
        }
    }

    private void switchSettingsTab(int index) {
        int prev = currentSettingsTab;
        currentSettingsTab = index;
        for (int i = 0; i < settingsNavCells.size(); i++) {
            applySettingsNavStyle(i, i == index);
        }
        // 批次号：连点侧栏时，旧面板淡出完成后才构建新面板，
        // 若期间又点了别的分类，早先那次必须作废，否则会把过期面板塞回来。
        final int token = ++settingsSwitchToken;

        Node old = settingsContentArea.getChildren().isEmpty() ? null : settingsContentArea.getChildren().get(0);
        // 切换方向：点后面的板块 → 新内容从右滑入；点前面的 → 从左滑入。
        // 有方向，滑入/滑出才连贯（否则只是"闪一下换页"）。
        // 首次进入没有旧面板可衔接，就只淡入、不横向滑。
        final double dir = (index >= prev) ? 1.0 : -1.0;
        final double slideDir = (old == null) ? 0.0 : dir;

        Runnable swapIn = () -> {
            if (token != settingsSwitchToken) return;
            Node panel = buildSettingsPanel(index);
            if (token != settingsSwitchToken) return;
            settingsContentArea.getChildren().setAll(panel);
            playSettingsPanelIn(panel, slideDir);
        };

        if (old == null) { swapIn.run(); return; }

        // 关键：先启动淡出动画，把新面板的构建推到下一帧。
        // 原来是在动画之前就同步把整块面板（几十个卡片/滑块/下拉）建完，
        // 点击后要先卡一下才开始动，观感就是"不丝滑"。
        // 旧内容朝"新内容来的反方向"滑出并淡出，给新内容让位。
        if (settingsSwitchOutTL != null) settingsSwitchOutTL.stop();   // 连点时停掉上一条，避免两条动画抢同一属性
        if (settingsSwitchInTL != null) settingsSwitchInTL.stop();     // 入场还没跑完就切走：先停下，免得和退场抢属性
        // 退场：透明度先走、位移/缩小稍慢一点（错开收尾），离场更轻，不像整块内容被同一帧抽走
        Timeline out = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(old.opacityProperty(), old.getOpacity()),
                        new KeyValue(old.scaleXProperty(), old.getScaleX()),
                        new KeyValue(old.scaleYProperty(), old.getScaleY()),
                        new KeyValue(old.translateXProperty(), old.getTranslateX())),
                new KeyFrame(Duration.millis(130),
                        new KeyValue(old.opacityProperty(), 0, Interpolator.EASE_IN)),
                new KeyFrame(Duration.millis(170),
                        new KeyValue(old.scaleXProperty(), 0.975, Interpolator.EASE_IN),
                        new KeyValue(old.scaleYProperty(), 0.975, Interpolator.EASE_IN),
                        new KeyValue(old.translateXProperty(), -34 * dir, Interpolator.EASE_IN)));
        settingsSwitchOutTL = out;
        out.setOnFinished(e -> Platform.runLater(swapIn));
        out.play();
    }

    /** 按分类构建对应的设置面板 */
    private Node buildSettingsPanel(int index) {
        return switch (index) {
            case 0 -> createPlaybackSettingsPanel();
            case 1 -> createLyricsSettingsPanel();
            case 2 -> createAccountSettingsPanel();
            case 3 -> createAppearanceSettingsPanel();
            case 4 -> createShortcutSettingsPanel();
            case 5 -> createToolboxSettingsPanel();
            case 6 -> createAboutSettingsPanel();
            default -> createPlaceholder("未知分类");
        };
    }

    /**
     * 新面板入场：按切换方向滑入 + 淡入 + 轻微放大/上浮。
     * dir=+1 从右滑入（点了后面的板块），dir=-1 从左滑入，dir=0 只淡入（首次进入）。
     * 四个属性错开收尾（淡入最快、放大最慢），滑入有了"甩尾"的余韵，不会同一瞬间全部停住。
     */
    private void playSettingsPanelIn(Node panel, double dir) {
        panel.setOpacity(0);
        panel.setScaleX(0.98);
        panel.setScaleY(0.98);
        panel.setTranslateX(44 * dir);
        panel.setTranslateY(14);
        Timeline in = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(panel.opacityProperty(), 0),
                        new KeyValue(panel.scaleXProperty(), 0.98),
                        new KeyValue(panel.scaleYProperty(), 0.98),
                        new KeyValue(panel.translateXProperty(), 44 * dir),
                        new KeyValue(panel.translateYProperty(), 14)),
                new KeyFrame(Duration.millis(240),
                        new KeyValue(panel.opacityProperty(), 1.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(380),
                        new KeyValue(panel.translateYProperty(), 0.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(480),
                        new KeyValue(panel.translateXProperty(), 0.0, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(560),
                        new KeyValue(panel.scaleXProperty(), 1.0, Interpolator.EASE_BOTH),
                        new KeyValue(panel.scaleYProperty(), 1.0, Interpolator.EASE_BOTH)));
        in.setOnFinished(e -> { panel.setTranslateX(0); panel.setTranslateY(0); });
        settingsSwitchInTL = in;
        in.play();
    }

    // ===== 播放设置 =====
    private StackPane createPlaybackSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        // 自动播放
        Node autoPlayBox = createCustomCheckBox(autoPlayOnStartup, v -> {
            autoPlayOnStartup = v;
            saveSettings();
            System.out.println("[settings] 自动播放 → " + v);
        });

        // 循环模式
        ComboBox<String> loopCombo = createComboBox("列表循环", "单曲循环", "随机播放");
        loopCombo.setValue(loopMode);
        loopCombo.setOnAction(e -> {
            loopMode = loopCombo.getValue();
            saveSettings();
            System.out.println("[settings] 循环模式 → " + loopMode);
        });

        // 默认音量：拖动即时生效（只改内存 + 音频），松手才落盘。
        // 原来在 onChange 里 saveSettings()，等于拖动过程中每帧写一次磁盘，是明显卡顿来源。
        // 写法与歌词字号滑块一致：onChange 预览、onRelease 落盘。
        final Slider[] volumeSliderRef = new Slider[1];
        Node volumeSlider = styleSettingsSlider(0, 100, defaultVolume, v -> {
            defaultVolume = (int) Math.round(v);
            if (audioPlayer != null) audioPlayer.setVolume(defaultVolume / 100.0);
        }, () -> {
            defaultVolume = (int) Math.round(volumeSliderRef[0].getValue());
            if (audioPlayer != null) audioPlayer.setVolume(defaultVolume / 100.0);
            saveSettings();
            System.out.println("[settings] 默认音量 → " + defaultVolume);
        });
        volumeSliderRef[0] = getSliderFromStyledBox(volumeSlider);

        // 音频质量
        ComboBox<String> qualityCombo = createComboBox("高音质", "标准音质");
        qualityCombo.setValue(highAudioQuality ? "高音质" : "标准音质");
        qualityCombo.setOnAction(e -> {
            String v = qualityCombo.getValue();
            boolean high = !"标准音质".equals(v);
            highAudioQuality = high;
            if (audioPlayer != null) audioPlayer.setHighQuality(high);
            saveSettings();
            System.out.println("[settings] 音频质量 → " + v);
            // 音频已下载到本地，改设置不会影响当前曲目，需重新拉取才生效（本地歌曲不涉及音质档位）
            if (currentBvid != null && audioPlayer != null && !currentBvid.startsWith("local:")) {
                audioPlayer.playBvid(currentBvid);
                setPlayIcon(true);
            }
        });

        content.getChildren().addAll(
                createSettingsCard("播放",
                        createSettingRow("启动时自动播放", "", autoPlayBox),
                        createSettingRow("循环模式", "", loopCombo),
                        createSettingRow("默认音量", "", volumeSlider)
                ),
                createSettingsCard("音频",
                        createSettingRow("音频质量", "", qualityCombo)
                )
        );
        content.getChildren().add(0, buildResetBar("播放设置", this::resetPlaybackSettings));
        return wrapSettingsScroll(content);
    }

    // ===== 歌词设置 =====
    private StackPane createLyricsSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        // 播放页右侧区域显示播放列表还是歌词（默认播放列表，即原本可点选的列表界面）
        ComboBox<String> displayCombo = createComboBox("播放列表", "歌词");
        displayCombo.setValue(playPageDisplay);
        displayCombo.setOnAction(e -> {
            playPageDisplay = displayCombo.getValue();
            saveSettings();
            System.out.println("[settings] 播放页显示 → " + playPageDisplay);
            applyPlayPageDisplay();
        });

        // 歌词来源优先级：按顺序尝试，前一个拿不到才试下一个
        ComboBox<String> sourceCombo = createComboBox(LYRIC_SOURCE_LABELS);
        sourceCombo.setValue(labelOfLyricSourceOrder(lyricSourceOrder));
        sourceCombo.setOnAction(e -> {
            String label = sourceCombo.getValue();
            List<String> order = LYRIC_SOURCE_ORDERS.get(label);
            if (order == null) return;
            lyricSourceOrder = order;
            saveSettings();
            System.out.println("[settings] 歌词来源 → " + label);
            // 换了来源就重新取一次，否则要等下一首歌才见效
            refreshLyricWithCurrentSettings();
        });

        // 字体（分中英文）：只列常用的一小撮（系统里真实存在的才列），避免几百项的下拉框没法用
        List<String> cnFams = pickFontFamilies(LYRIC_FONT_CN_CANDIDATES, null, lyricFontCN);
        List<String> enFams = pickFontFamilies(LYRIC_FONT_EN_CANDIDATES, EMBEDDED_FONT_OPTION, lyricFontEN);
        ComboBox<String> fontCnCombo = createComboBox(cnFams.toArray(new String[0]));
        fontCnCombo.setValue(lyricFontCN);
        fontCnCombo.setOnAction(e -> {
            String v = fontCnCombo.getValue();
            if (v == null || v.trim().isEmpty()) return;
            lyricFontCN = v.trim();
            saveSettings();
            if (lyricView != null) lyricView.setFontFamilies(lyricFontCN, lyricFontEN);
            applyD3();
            System.out.println("[settings] 中文字体 → " + lyricFontCN);
        });
        // 支持把字体文件（ttf/otf/ttc）从文件管理器拖入，直接注入为中文字体
        fontCnCombo.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles()
                    && e.getDragboard().getFiles().stream().anyMatch(PlayerApp::isFontFile)) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        fontCnCombo.setOnDragDropped(e -> {
            boolean ok = false;
            if (e.getDragboard().hasFiles()) {
                for (java.io.File fx : e.getDragboard().getFiles()) {
                    if (!isFontFile(fx)) continue;
                    java.io.File saved = copyFontToData(fx);            // 复制字体到应用数据目录
                    String loadPath = (saved != null) ? saved.getAbsolutePath() : fx.getAbsolutePath();
                    Font ft = Font.loadFont(new java.io.File(loadPath).toURI().toString(), 12);
                    if (ft != null) {
                        String fam = ft.getFamily();
                        lyricFontCN = fam;
                        lyricFontCNPath = loadPath;                       // 持久化副本路径（存的是字体本身）
                        if (!fontCnCombo.getItems().contains(fam)) fontCnCombo.getItems().add(fam);
                        fontCnCombo.setValue(fam);
                        saveSettings();
                        if (lyricView != null) lyricView.setFontFamilies(lyricFontCN, lyricFontEN);
                        applyD3();
                        System.out.println("[settings] 中文字体(拖入) → " + fam + " @ " + loadPath);
                        ok = true;
                    }
                }
            }
            e.setDropCompleted(ok);
            e.consume();
        });
        ComboBox<String> fontEnCombo = createComboBox(enFams.toArray(new String[0]));
        fontEnCombo.setValue(lyricFontEN);
        fontEnCombo.setOnAction(e -> {
            String v = fontEnCombo.getValue();
            if (v == null || v.trim().isEmpty()) return;
            lyricFontEN = v.trim();
            saveSettings();
            if (lyricView != null) lyricView.setFontFamilies(lyricFontCN, lyricFontEN);
            applyD3();
            System.out.println("[settings] 英文字体 → " + lyricFontEN);
        });
        // 支持把字体文件（ttf/otf/ttc）从文件管理器拖入，直接注入为英文字体
        fontEnCombo.setOnDragOver(e -> {
            if (e.getDragboard().hasFiles()
                    && e.getDragboard().getFiles().stream().anyMatch(PlayerApp::isFontFile)) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        fontEnCombo.setOnDragDropped(e -> {
            boolean ok = false;
            if (e.getDragboard().hasFiles()) {
                for (java.io.File fx : e.getDragboard().getFiles()) {
                    if (!isFontFile(fx)) continue;
                    java.io.File saved = copyFontToData(fx);            // 复制字体到应用数据目录
                    String loadPath = (saved != null) ? saved.getAbsolutePath() : fx.getAbsolutePath();
                    Font ft = Font.loadFont(new java.io.File(loadPath).toURI().toString(), 12);
                    if (ft != null) {
                        String fam = ft.getFamily();
                        lyricFontEN = fam;
                        lyricFontENPath = loadPath;                       // 持久化副本路径（存的是字体本身）
                        if (!fontEnCombo.getItems().contains(fam)) fontEnCombo.getItems().add(fam);
                        fontEnCombo.setValue(fam);
                        saveSettings();
                        if (lyricView != null) lyricView.setFontFamilies(lyricFontCN, lyricFontEN);
                        applyD3();
                        System.out.println("[settings] 英文字体(拖入) → " + fam + " @ " + loadPath);
                        ok = true;
                    }
                }
            }
            e.setDropCompleted(ok);
            e.consume();
        });

        // 歌词字体大小（主窗口歌词视图）：拖动实时生效，范围 12–36px
        Node fontSizeBox = rangedSlider(12, 36, lyricFontSize, 1, v -> ((int) Math.round(v)) + " px",
                v -> {
                    lyricFontSize = (int) Math.round(v);
                    if (lyricView != null) lyricView.setFontSize(lyricFontSize);
                    applyD3();
                },
                () -> { saveSettings(); System.out.println("[settings] 歌词字号 → " + lyricFontSize + "px"); });

        // 是否加粗歌词（普通行也用粗体）
        Node boldBox = createCustomCheckBox(lyricBold, v -> {
            lyricBold = v;
            saveSettings();
            if (lyricView != null) lyricView.setBold(lyricBold);
            System.out.println("[settings] 加粗歌词 → " + v);
        });

        // 3D 桌面歌词（LyricRendererFX）：独立悬浮窗，由播放进度驱动
        Node rendererBox = createCustomCheckBox(useLyricRendererFX, v -> {
            useLyricRendererFX = v;
            saveSettings();
            syncLyricRenderer();
            System.out.println("[settings] 3D 桌面歌词 → " + v);
        });

        // 3D 桌面歌词显示在哪块屏幕：动态读取当前所有屏幕，切屏时关闭→重开悬浮窗
        ComboBox<String> screenCombo = new ComboBox<>();
        screenCombo.getStyleClass().add("pcl-combo");
        screenCombo.setPrefWidth(160);
        bindPopupFade(screenCombo);
        bindComboHoverScale(screenCombo);
        {
            List<javafx.stage.Screen> allScreens = javafx.stage.Screen.getScreens();
            javafx.stage.Screen primary = javafx.stage.Screen.getPrimary();
            for (int i = 0; i < allScreens.size(); i++) {
                javafx.stage.Screen s = allScreens.get(i);
                javafx.geometry.Rectangle2D b = s.getBounds();
                boolean isPrimary = (s == primary);
                String label = "屏幕 " + i + (isPrimary ? "（主）" : "")
                        + "  " + (int) b.getWidth() + "x" + (int) b.getHeight();
                screenCombo.getItems().add(label);
            }
            int idx = Math.max(0, Math.min(d3ScreenIndex, allScreens.size() - 1));
            d3ScreenIndex = idx;
            screenCombo.setValue(screenCombo.getItems().get(idx));
        }
        screenCombo.valueProperty().addListener((obs, oldVal, newVal) -> {
            List<javafx.stage.Screen> allScreens = javafx.stage.Screen.getScreens();
            int idx = screenCombo.getSelectionModel().getSelectedIndex();
            if (idx < 0 || idx >= allScreens.size()) return;
            d3ScreenIndex = idx;
            saveSettings();
            // 切屏时必须关闭再打开（窗口位置/尺寸依赖新屏幕 bounds）
            if (LyricRendererFX.isShowing()) {
                LyricRendererFX.closePreviewNow();
            }
            syncLyricRenderer();
            System.out.println("[settings] 3D 屏幕 → " + idx);
        });

        // 3D 歌词水平位置：连续滑块（任意位置都能停）+ 左/中/右 一键定位
        // 桌面歌词是全屏透明窗且整窗鼠标穿透，没法靠拖动窗口来挪位置，所以这里给出精确控制
        lyricAnchorSlider = new Slider(0, 1, d3AnchorX);
        // 注意：Slider 没有 setStep（那是 ScrollBar 的），步进要用 blockIncrement
        lyricAnchorSlider.setBlockIncrement(0.01);
        lyricAnchorSlider.getStyleClass().add("progress-slider");
        lyricAnchorSlider.setCursor(Cursor.HAND);
        lyricAnchorSlider.setPrefWidth(150);
        lyricAnchorSlider.setShowTickLabels(false);
        lyricAnchorSlider.setShowTickMarks(false);
        setupSliderTrackFill(lyricAnchorSlider);
        Label anchorValLabel = new Label(Math.round(d3AnchorX * 100) + "%");
        anchorValLabel.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;-fx-font-weight:bold;");
        anchorValLabel.setPrefWidth(44);
        anchorValLabel.setAlignment(Pos.CENTER);
        lyricAnchorSlider.valueProperty().addListener((obs, o, n) -> {
            anchorValLabel.setText(Math.round(n.doubleValue() * 100) + "%");
            d3AnchorX = n.doubleValue();
            lyricAnchor = nearestAnchorLabel(d3AnchorX);
            applyLyricAnchor();
        });
        HBox anchorRow = new HBox(6, anchorValLabel, lyricAnchorSlider);
        anchorRow.setAlignment(Pos.CENTER_RIGHT);
        Button resetAnchor = new Button("重置");
        resetAnchor.setStyle("-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:4 12;-fx-cursor:hand;");
        attachButtonFx(resetAnchor);
        resetAnchor.setOnAction(e -> {
            // 回到原先的左侧位置（anchorX = 0.18）
            if (lyricAnchorSlider != null) lyricAnchorSlider.setValue(0.18);
            d3AnchorX = 0.18;
            lyricAnchor = "左";
            applyLyricAnchor();
            saveSettings();
            System.out.println("[settings] 3D 歌词位置 → 重置为左侧");
        });
        anchorRow.getChildren().add(resetAnchor);

        // 倾角自适应开启时：倾角角度由歌词位置自动按比例算出（固定基准 + 位置缩放），
        // 手动「透视倾角」滑块不再生效，故在此同步禁用该滑块
        final Node[] rotateZBoxRef = new Node[1];
        final Label[] rotateZLabelRef = new Label[1];
        Node autoFlipBox = createCustomCheckBox(d3AutoFlipRotate, v -> {
            d3AutoFlipRotate = v;
            applyD3();
            saveSettings();
            if (rotateZBoxRef[0] != null) rotateZBoxRef[0].setDisable(v);
            // 禁用时滑块上的数值已不代表实际角度，改显"自动"，避免误导
            if (rotateZLabelRef[0] != null) rotateZLabelRef[0].setText(v ? "自动" : fmtDouble(d3RotateZ));
            System.out.println("[settings] 3D 倾角自适应 → " + v);
        });

        // ===== 3D 歌词效果参数（默认即原版值，拖动实时生效）=====
        Node rotateZBox = rangedSlider(0, 60, d3RotateZ, 1, v -> fmtDouble(v),
                v -> { d3RotateZ = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 倾角 → " + fmtDouble(d3RotateZ)); });
        rotateZBoxRef[0] = rotateZBox;
        rotateZLabelRef[0] = getLabelFromRangedBox(rotateZBox);
        rotateZBox.setDisable(d3AutoFlipRotate);   // 倾角自适应默认开启时禁用手动透视倾角
        if (d3AutoFlipRotate && rotateZLabelRef[0] != null) rotateZLabelRef[0].setText("自动");
        Node minScaleBox = rangedSlider(0.3, 1.0, d3MinScale, 0.05, v -> fmtDouble(v),
                v -> { d3MinScale = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 远端最小缩放 → " + fmtDouble(d3MinScale)); });
        Node boostBox = rangedSlider(0.5, 4.0, d3MaxScaleBoost, 0.05, v -> fmtDouble(v),
                v -> { d3MaxScaleBoost = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 放大增益 → " + fmtDouble(d3MaxScaleBoost)); });
        Node affectBox = rangedSlider(1, 15, d3AffectRows, 1, v -> fmtDouble(v),
                v -> { d3AffectRows = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 影响行数 → " + fmtDouble(d3AffectRows)); });
        Node transBox = rangedSlider(0.3, 3.0, d3TransRange, 0.1, v -> fmtDouble(v),
                v -> { d3TransRange = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 过渡范围 → " + fmtDouble(d3TransRange)); });
        Node zoomBox = rangedSlider(1.0, 6.0, d3ZoomPower, 0.1, v -> fmtDouble(v),
                v -> { d3ZoomPower = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 缓动指数 → " + fmtDouble(d3ZoomPower)); });
        Node scaleBigBox = rangedSlider(1.0, 2.5, d3ScaleBig, 0.05, v -> fmtDouble(v),
                v -> { d3ScaleBig = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 高亮缩放 → " + fmtDouble(d3ScaleBig)); });
        Node scaleSmallBox = rangedSlider(0.4, 1.2, d3ScaleSmall, 0.05, v -> fmtDouble(v),
                v -> { d3ScaleSmall = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 普通缩放 → " + fmtDouble(d3ScaleSmall)); });
        Node strokeBox = rangedSlider(0, 6, d3StrokeWidth, 0.5, v -> fmtDouble(v),
                v -> { d3StrokeWidth = v; applyD3(); },
                () -> { saveSettings(); System.out.println("[settings] 3D 描边 → " + fmtDouble(d3StrokeWidth)); });
        Node strokeAutoBox = createCustomCheckBox(d3StrokeAuto, v -> {
            d3StrokeAuto = v;
            saveSettings();
            applyD3();
            System.out.println("[settings] 描边自动反色 → " + v);
        });
        // 3D 歌词上下高斯模糊开关：关掉后远近行不再模糊，只保留缩放/透明度层次
        Node blurBox = createCustomCheckBox(d3BlurEnabled, v -> {
            d3BlurEnabled = v;
            saveSettings();
            applyD3();
            System.out.println("[settings] 3D 上下高斯模糊 → " + v);
        });

        // 3D 歌词配色方案：颜色定义在 resources/lyric3d_colors.json，切换即时生效
        ComboBox<String> d3ColorCombo = createComboBox(D3_COLOR_PRESETS.keySet().toArray(new String[0]));
        d3ColorCombo.setValue(D3_COLOR_PRESETS.containsKey(d3ColorScheme) ? d3ColorScheme : D3_COLOR_DEFAULT);
        d3ColorCombo.setOnAction(e -> {
            String v = d3ColorCombo.getValue();
            if (v == null || !D3_COLOR_PRESETS.containsKey(v)) return;
            d3ColorScheme = v;
            applyD3ColorScheme();
            saveSettings();
            System.out.println("[settings] 3D 配色 → " + v);
        });

        content.getChildren().addAll(
                createSettingsCard("显示",
                        createSettingRow("播放页显示", "", displayCombo)
                ),
                createSettingsCard("歌词来源",
                        createSettingRow("优先级", "", sourceCombo)
                ),
                createSettingsCard("歌词样式",
                        createSettingRow("中文字体", "", fontCnCombo),
                        createSettingRow("英文字体", "", fontEnCombo),
                        createSettingRow("字体大小", "", fontSizeBox),
                        createSettingRow("加粗", "", boldBox)
                ),
                createSettingsCard("3D 歌词",
                        createSettingRow("桌面歌词悬浮窗", "", rendererBox),
                        createSettingRow("显示屏幕", "", screenCombo),
                        createSettingRow("配色方案", "", d3ColorCombo),
                        createSettingRow("水平位置", "", anchorRow),
                        createSettingRow("倾角自适应", "", autoFlipBox),
                        createSettingRow("透视倾角", "", rotateZBox),
                        createSettingRow("远端最小缩放", "", minScaleBox),
                        createSettingRow("放大增益", "", boostBox),
                        createSettingRow("影响行数", "", affectBox),
                        createSettingRow("过渡范围", "", transBox),
                        createSettingRow("缓动指数", "", zoomBox),
                        createSettingRow("高亮缩放", "", scaleBigBox),
                        createSettingRow("普通缩放", "", scaleSmallBox),
                        createSettingRow("描边", "", strokeBox),
                        createSettingRow("描边自动反色", "", strokeAutoBox),
                        createSettingRow("上下高斯模糊", "", blurBox)
                )
        );
        content.getChildren().add(0, buildResetBar("歌词设置", this::resetLyricsSettings));
        return wrapSettingsScroll(content);
    }

    /** 换来源后按新顺序重新取当前这首歌的歌词 */
    private void refreshLyricWithCurrentSettings() {
        String bvid = currentBvid;
        if (bvid != null && !bvid.isEmpty() && lyricView != null) lyricView.loadLyric(bvid, lyricSourceOrder);
    }

    /**
     * 把当前歌曲的歌词 + 进度同步给 LyricRendererFX 悬浮窗。
     * useLyricRendererFX 关闭时关闭悬浮窗；开启且尚未打开时先打开（鼠标穿透、适度尺寸）。
     * 由歌词加载完成回调与设置开关触发；进度由 onProgress 单独驱动。
     */
    private void syncLyricRenderer() {
        // 统一在 JavaFX 应用线程执行，保证"关闭→置空→再打开"的先后顺序，
        // 避免异步关闭导致 isShowing() 误判、重开时跳过 showPreview 而不显示。
        javafx.application.Platform.runLater(() -> {
            if (!useLyricRendererFX) {
                LyricRendererFX.closePreviewNow();   // 同步关闭并立即置空
                return;
            }
            if (!LyricRendererFX.isShowing()) {
                LyricRendererFX.LyricConfig cfg = LyricRendererFX.getConfig();
                cfg.externalMode = true;            // 由本程序喂歌词，不加载演示/文件/网络
                cfg.clickThrough = true;            // 整窗鼠标穿透，完全不挡下方操作
                // 全屏透明窗口：文字按 anchorX 精确定位（整窗可点击穿透）
                cfg.anchorX = d3AnchorX;
                // 选目标屏幕（主屏 index=0，多屏时可切）
                List<javafx.stage.Screen> screens = javafx.stage.Screen.getScreens();
                javafx.stage.Screen target = (d3ScreenIndex >= 0 && d3ScreenIndex < screens.size())
                        ? screens.get(d3ScreenIndex) : javafx.stage.Screen.getPrimary();
                javafx.geometry.Rectangle2D sb = target.getBounds();
                cfg.width = (int) sb.getWidth() - 2;
                cfg.height = (int) sb.getHeight() - 2;
                cfg.screenMinX = (int) sb.getMinX();
                cfg.screenMinY = (int) sb.getMinY();

                applyD3(cfg);   // 把当前 3D 参数写入配置
                LyricRendererFX.showPreview();
            }
            if (lyricView != null) {
                java.util.List<LyricView.LyricLine> src = lyricView.getCurrentLines();
                if (src != null && !src.isEmpty()) {
                    java.util.List<LyricRendererFX.LyricLine> dst = new java.util.ArrayList<>();
                    for (LyricView.LyricLine l : src) dst.add(new LyricRendererFX.LyricLine(l.text, l.start, l.end));
                    LyricRendererFX.setLyrics(dst);
                } else {
                    LyricRendererFX.clearLyrics();
                }
                LyricRendererFX.setProgress(lastProgressMs / 1000.0);
            }
            // 同步给 Folia 全屏窗口（如果开着）
            syncFoliaAll();
        });
    }

    /** 应用 3D 歌词水平位置（连续锚点 0~1）：全屏窗口下直接改文字水平锚点（整窗仍完全穿透），实时生效 */
    private void applyLyricAnchor() {
        if (LyricRendererFX.isShowing()) {
            LyricRendererFX.LyricConfig cfg = LyricRendererFX.getConfig();
            cfg.anchorX = d3AnchorX;
        }
    }

    /** 把连续锚点映射回最接近的 左/中/右 标签（仅用于兼容旧存档与显示） */
    private static String nearestAnchorLabel(double anchorX) {
        if (Math.abs(anchorX - 0.18) < 0.08) return "左";
        if (Math.abs(anchorX - 0.78) < 0.08) return "右";
        return "中";
    }

    /** 把当前 3D 参数写入配置（窗口未开时也直接改 getConfig() 的对象，开窗即生效） */
    private void applyD3() { applyD3(LyricRendererFX.getConfig()); }
    /** 把字体选项名解析为 JavaFX Font。选项 "Computer Modern Italic" 映射到嵌入字体（斜体），其余直接用系统族名 */
    public static javafx.scene.text.Font resolveLyricFont(String option, FontWeight fw, double size) {
        if (EMBEDDED_FONT_OPTION.equals(option) && EMBEDDED_CM_FAMILY != null)
            return javafx.scene.text.Font.font(EMBEDDED_CM_FAMILY, javafx.scene.text.FontPosture.ITALIC, size);
        return javafx.scene.text.Font.font(option, fw, size);
    }

    /**
     * 筛出字体下拉框的候选项：只保留系统里真实存在的常用字体（数量控制在 5~10 个）。
     * 嵌入字体选项固定保留；当前已选字体也必须保留（可能是用户拖入的自定义字体）。
     */
    private static List<String> pickFontFamilies(List<String> candidates, String embeddedOption, String current) {
        java.util.Set<String> installed = new java.util.HashSet<>(Font.getFamilies());
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        if (embeddedOption != null) out.add(embeddedOption);
        for (String c : candidates) {
            if (installed.contains(c)) out.add(c);
        }
        if (current != null && !current.trim().isEmpty() && !out.contains(current.trim())) {
            out.add(current.trim());   // 当前正在用的字体不能从列表里消失
        }
        return new java.util.ArrayList<>(out);
    }

    // ===== Folia 全屏歌词视觉 =====

    /**
     * 关闭 Folia 时：用 Folia 关闭前上报的进度（sendBeacon）同步回主播放器；
     * 没收到上报时按墙钟兜底推算。恢复主播放器播放与 3D 歌词。
     */
    private void restoreFromFolia() {
        if (!foliaOwningAudio) return;

        foliaOwningAudio = false;
        if (audioPlayer != null) audioPlayer.hostMode = false;

        double foliaSec;
        boolean shouldResume;
        if (foliaCloseSec >= 0) {
            // 优先用关闭上报的精确进度/播放态
            foliaSec = foliaCloseSec;
            shouldResume = foliaClosePlaying;
            System.out.println("[Folia] 关闭接管，上报进度=" + foliaSec + "s");
        } else {
            // 兜底：墙钟推算（openFoliaFullscreen 时记录了起点）
            foliaSec = foliaOpenWallTime > 0
                ? (System.currentTimeMillis() - foliaOpenWallTime) / 1000.0
                : foliaPrevProgressMs / 1000.0;
            shouldResume = foliaResumedMain;
            System.out.println("[Folia] 关闭接管，墙钟进度=" + foliaSec + "s");
        }
        foliaCloseSec = -1;
        foliaCloseReportedAt = 0;

        final double seekMs = foliaSec * 1000.0;
        final boolean doResume = shouldResume;
        Platform.runLater(() -> {
            try {
                if (audioPlayer != null && seekMs > 0) audioPlayer.seekTo(seekMs);
                if (lyricView != null) lyricView.updateMillis(seekMs);
                if (doResume && audioPlayer != null && !audioPlayer.isPlaying()) {
                    audioPlayer.resume();
                    if (lyricView != null) lyricView.start();
                    setPlayIcon(true);
                }
                if (foliaPrevRendererFX && !useLyricRendererFX) {
                    useLyricRendererFX = true;
                    syncLyricRenderer();
                }
            } catch (Exception e) {
                System.out.println("[Folia] 恢复主播放器失败: " + e.getMessage());
            }
        });
    }

    /** 打开原生 Folia：起 HttpServer serving dist + /api/state 喂数据 + Desktop.browse 打开浏览器 */
    private void openFoliaFullscreen() {
        if (!javafx.application.Platform.isFxApplicationThread()) {
            javafx.application.Platform.runLater(this::openFoliaFullscreen);
            return;
        }
        foliaLog("open requested, cwd=" + new File(".").getAbsolutePath());
        try {
            // 1) 优先用开发路径：folia-extracted/folia-major-main/dist/（source build，无需 copy）
            File devDist = new File("folia-extracted", "folia-major-main/dist");
            if (devDist.exists()) {
                continueFoliaStartup(devDist);
                return;
            }
            // 打包版：解到 ~/.pcl-player/folia-dist，只解一次
            final File stable = new File(System.getProperty("user.home"), ".pcl-player/folia-dist");
            if (new File(stable, "index.html").exists()) {
                foliaLog("reuse dist → " + stable);
                continueFoliaStartup(stable);
                return;
            }
            // 首次：后台解压（近 2000 个文件，不能在 FX 线程上做，否则界面会“卡一下”）
            foliaLog("extracting dist in background → " + stable);
            new Thread(() -> {
                try {
                    deleteDirRecursive(stable);
                    stable.mkdirs();
                    copyResourceDirTo("/folia-dist", stable);
                    foliaLog("extracted dist → " + stable);
                    javafx.application.Platform.runLater(() -> continueFoliaStartup(stable));
                } catch (Throwable ex) {
                    foliaLog("FAIL extract: " + ex + "\n" + stackTraceToString(ex));
                    javafx.application.Platform.runLater(
                            () -> foliaError("Folia 资源解压失败：\n" + ex + "\n\n日志：" + foliaLogPath()));
                }
            }, "folia-extract").start();
        } catch (Throwable ex) {
            foliaLog("FAIL open: " + ex + "\n" + stackTraceToString(ex));
            foliaError("启动 Folia 失败：\n" + ex + "\n\n日志：" + foliaLogPath());
        }
    }

    /** dist 已就绪后真正启动 HTTP 服务 + 浏览器（必须在 FX 线程） */
    private void continueFoliaStartup(File distDir) {
        try {
            if (distDir == null || !new File(distDir, "index.html").exists()) {
                foliaLog("FAIL dist missing index.html: " + distDir);
                foliaError("找不到 Folia 资源（index.html 缺失）：\n" + distDir);
                return;
            }
            System.out.println("[Folia] 用 dist 目录: " + distDir.getAbsolutePath());

                // 2) 起 HttpServer（serve SPA + /__audio + /api/state）
                startFoliaHttpServer(distDir);
                String foliaUrl = "http://localhost:" + foliaHttpPort + "/index.html?host=1";
                foliaLog("server port=" + foliaHttpPort + " url=" + foliaUrl);
                System.out.println("[Folia] 原生启动: " + foliaUrl);

                // 3) 接管声音：暂停主播放器、关 3D 悬浮窗、记录墙钟起点。
                //    关闭 Folia 时按墙钟推算进度、恢复主播放器 + 3D。
                foliaPrevProgressMs = lastProgressMs;
                foliaOpenWallTime = System.currentTimeMillis();
                foliaPrevRendererFX = useLyricRendererFX;
                foliaResumedMain = (audioPlayer != null && audioPlayer.isPlaying());
                foliaOwningAudio = true;
                // 重置关闭上报状态（本次会话尚未关闭）
                foliaCloseSec = -1;
                foliaCloseReportedAt = 0;
                // 打开 Folia 即无条件暂停主播放器，并进入 hostMode（后续切歌只准备文件，不出声）
                if (audioPlayer != null) { audioPlayer.hostMode = true; audioPlayer.pause(); }
                if (lyricView != null) lyricView.pause();
                if (useLyricRendererFX) { useLyricRendererFX = false; syncLyricRenderer(); }
                System.out.println("[Folia] 主播放器已暂停，3D 歌词已关闭，prevProgress=" + foliaPrevProgressMs + "ms");

                // 后台补齐歌单元数据：缺标题/作者的条目用 B 站接口补全，
                // Folia 队列里才不会只显示 bvid 和 ui.unknownArtist
                new Thread(() -> {
                    try {
                        List<FavVideo> list = getPlayingQueue();
                        if (list == null) return;
                        int fixed = 0;
                        for (FavVideo v : list) {
                            if (!foliaOwningAudio) break;
                            boolean needTitle = v.title == null || v.title.isEmpty() || v.title.equals(v.bvid);
                            boolean needUp = v.upName == null || v.upName.isEmpty();
                            if (!needTitle && !needUp) continue;
                            FavVideo m = fetchVideoMeta(v.bvid);
                            if (m == null) continue;
                            if (needTitle && m.title != null && !m.title.isEmpty()) v.title = m.title;
                            if (needUp && m.upName != null) v.upName = m.upName;
                            fixed++;
                        }
                        if (fixed > 0) System.out.println("[Folia] 歌单元数据补齐: " + fixed + " 首");
                    } catch (Exception ignored) {}
                }, "folia-meta-prefetch").start();

                // 4) 用检测到的浏览器以独立窗口启动，Desktop.browse 兜底
                //    首次开启先提示退出全屏的方式，并声明 Folia 原作者（只弹一次）
                if (!foliaFullscreenTipShown) {
                    foliaLog("showing first-run tip");
                    Alert tip = new Alert(Alert.AlertType.INFORMATION);
                    tip.setTitle("Folia 全屏提示");
                    tip.setHeaderText("Folia 即将以全屏独立窗口启动");
                    tip.setContentText(
                            "退出 / 切换全屏：\n" +
                            "  · 长按 Esc 键\n" +
                            "  · 或按 F11\n\n" +
                            "Folia 原作者：chthollyphile\n" +
                            "项目地址：github.com/chthollyphile/folia-major（AGPL-3.0）\n" +
                            "感谢原作者及所有贡献者。");
                    if (primaryStage != null) tip.initOwner(primaryStage);
                    tip.getButtonTypes().setAll(new ButtonType("知道了", ButtonBar.ButtonData.OK_DONE));
                    tip.showAndWait();
                    foliaLog("tip dismissed");
                    foliaFullscreenTipShown = true;
                    saveSettings();
                }
                String browserExe = detectBrowserExecutable();
                foliaLog("browser=" + browserExe);
                if (browserExe != null) {
                    String exeLower = browserExe.toLowerCase();
                    boolean chromium = exeLower.contains("chrome") || exeLower.contains("msedge");
                    if (chromium) {
                        // --app 模式：去掉地址栏/标签页，得到像桌面应用一样的独立窗口。
                        // 使用独立 user-data-dir，避免和用户日常浏览的标签页/会话混在一起。
                        String profileDir = System.getProperty("user.home") + "/.pcl-player/folia-app-profile";
                        new File(profileDir).mkdirs();
                        javafx.geometry.Rectangle2D vb = javafx.stage.Screen.getPrimary().getVisualBounds();
                        int winW = (int) Math.max(1024, vb.getWidth() * 0.92);
                        int winH = (int) Math.max(700, vb.getHeight() * 0.92);
                        try {
                            Process p = new ProcessBuilder(browserExe,
                                    "--app=" + foliaUrl,
                                    "--start-fullscreen",
                                    "--window-size=" + winW + "," + winH,
                                    "--user-data-dir=" + profileDir,
                                    "--no-first-run",
                                    "--no-default-browser-check",
                                    "--autoplay-policy=no-user-gesture-required").start();
                            foliaLog("started browser pid=" + p.pid() + " args=" + winW + "x" + winH);
                            System.out.println("[Folia] 全屏独立窗口启动: " + browserExe);
                        } catch (Exception launchEx) {
                            foliaLog("browser launch failed: " + launchEx + "\n" + stackTraceToString(launchEx));
                            java.awt.Desktop.getDesktop().browse(new java.net.URI(foliaUrl));
                            foliaLog("fallback Desktop.browse after failure");
                        }
                    } else {
                        Process p = new ProcessBuilder(browserExe, foliaUrl).start();
                        foliaLog("started browser(plain) pid=" + p.pid());
                        System.out.println("[Folia] 浏览器窗口启动: " + browserExe);
                    }
                } else {
                    java.awt.Desktop d = java.awt.Desktop.getDesktop();
                    if (d.isSupported(java.awt.Desktop.Action.BROWSE)) {
                        d.browse(new java.net.URI(foliaUrl));
                        foliaLog("Desktop.browse fallback");
                        System.out.println("[Folia] 无专用浏览器，Desktop.browse 兜底");
                    } else {
                        new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", foliaUrl).start();
                        foliaLog("rundll32 fallback");
                    }
                }

                // 5) 启动浏览器存活监控（8 秒无请求 → 浏览器关了 → 自动恢复音量/进度）
                startFoliaWatchdog();
            } catch (Throwable ex) {
                foliaLog("FAIL " + ex + "\n" + stackTraceToString(ex));
                System.err.println("[Folia] 启动失败: " + ex.getMessage());
                ex.printStackTrace();
                stopFoliaWatchdog();
                stopFoliaHttpServer();
                foliaError("启动 Folia 失败：\n" + ex + "\n\n日志：" + foliaLogPath());
            }
    }

    private void foliaError(String msg) {
        try {
            Alert a = new Alert(Alert.AlertType.ERROR);
            a.setTitle("Folia");
            a.setHeaderText("Folia 无法启动");
            a.setContentText(msg);
            a.show();
        } catch (Throwable ignored) {}
    }

    private static String foliaLogPath() {
        return new File(System.getProperty("user.home"), ".pcl-player/folia.log").getAbsolutePath();
    }

    /** 把 classpath 下资源目录拷贝到系统临时目录，返回目标目录 */
    private File copyResourceDirToTemp(String resourcePath) throws Exception {
        File tmpDir = File.createTempFile("folia-dist-", "");
        tmpDir.delete();
        tmpDir.mkdirs();
        tmpDir.deleteOnExit();
        return copyResourceDirTo(resourcePath, tmpDir);
    }

    /** 把 classpath 下的资源目录复制到指定目录：文件系统直拷，jar 内则全量解出 */
    private File copyResourceDirTo(String resourcePath, File tmpDir) throws Exception {
        // 先处理 resource 在文件系统还是 JAR 里
        java.net.URL url = getClass().getResource(resourcePath);
        if (url == null) {
            System.err.println("[Folia] resource not found: " + resourcePath);
            return null;
        }

        if (url.getProtocol().equals("file")) {
            // 开发态：直接文件系统拷贝
            File srcDir = new File(url.toURI());
            copyDirRecursive(srcDir, tmpDir);
            return tmpDir;
        }

        // JAR 态（含 jpackage 打包后的 app-image）：直接遍历 jar 条目，把整个 folia-dist 全量解出。
        // 旧实现按硬编码文件名逐个拷贝，dist 里新增的 runtime-config.js 等文件会漏掉，
        // 打包版打开 Folia 时页面空白 / 按钮像没反应。
        String prefix = resourcePath.substring(1) + "/";   // "folia-dist/"
        File jarFile = null;
        try {
            java.net.URL cs = getClass().getProtectionDomain().getCodeSource().getLocation();
            if (cs != null) {
                File f = new File(cs.toURI());
                if (f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) jarFile = f;
            }
        } catch (Exception ignored) {}

        if (jarFile != null) {
            int copied = 0;
            try (java.util.jar.JarFile jf = new java.util.jar.JarFile(jarFile)) {
                java.util.Enumeration<java.util.jar.JarEntry> en = jf.entries();
                while (en.hasMoreElements()) {
                    java.util.jar.JarEntry je = en.nextElement();
                    if (je.isDirectory() || !je.getName().startsWith(prefix)) continue;
                    File dst = new File(tmpDir, je.getName().substring(prefix.length()));
                    File parent = dst.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (java.io.InputStream is = jf.getInputStream(je)) {
                        java.nio.file.Files.copy(is, dst.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                    copied++;
                }
            }
            System.out.println("[Folia] 从 jar 解出 " + copied + " 个文件 → " + tmpDir);
            return tmpDir;
        }

        // 最后兜底：按已知文件名逐个拷贝（资源不在 jar 也不在文件系统时）
        try (java.io.InputStream is = getClass().getResourceAsStream(resourcePath + "/index.html")) {
            if (is != null) {
                copyResourceFile(resourcePath + "/index.html", new File(tmpDir, "index.html"));
                copyResourceSubDir(resourcePath + "/assets", new File(tmpDir, "assets"));
                copyResourceFile(resourcePath + "/runtime-config.js", new File(tmpDir, "runtime-config.js"));
                copyResourceFile(resourcePath + "/favicon.ico", new File(tmpDir, "favicon.ico"));
            } else {
                System.err.println("[Folia] index.html 读取失败，无法解出 dist");
            }
        }
        return tmpDir;
    }

    /** Folia 启动诊断日志：打包版没有控制台，写文件便于排查（~/.pcl-player/folia.log） */
    private static void foliaLog(String msg) {
        try {
            File dir = new File(System.getProperty("user.home"), ".pcl-player");
            dir.mkdirs();
            File f = new File(dir, "folia.log");
            String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss").format(new Date())
                    + "  " + msg + System.lineSeparator();
            java.nio.file.Files.writeString(f.toPath(), line,
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (Exception ignored) {}
    }

    private static String stackTraceToString(Throwable t) {
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        return sw.toString();
    }

    private static void deleteDirRecursive(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children != null) for (File c : children) deleteDirRecursive(c);
        dir.delete();
    }

    private void copyDirRecursive(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            if (!dst.exists()) dst.mkdirs();
            File[] children = src.listFiles();
            if (children != null) for (File f : children) {
                copyDirRecursive(f, new File(dst, f.getName()));
            }
        } else {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(src);
                 java.io.FileOutputStream fos = new java.io.FileOutputStream(dst)) {
                fis.transferTo(fos);
            }
            dst.deleteOnExit();
        }
    }

    private void copyResourceFile(String resPath, File dst) throws Exception {
        try (java.io.InputStream is = getClass().getResourceAsStream(resPath)) {
            if (is == null) return;
            dst.getParentFile().mkdirs();
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(dst)) {
                is.transferTo(fos);
            }
            dst.deleteOnExit();
        }
    }

    private void copyResourceSubDir(String resPath, File dstDir) throws Exception {
        java.net.URL url = getClass().getResource(resPath);
        if (url == null) return;
        dstDir.mkdirs();
        if (url.getProtocol().equals("file")) {
            File srcDir = new File(url.toURI());
            copyDirRecursive(srcDir, dstDir);
        } else {
            // JAR 里枚举：先尝试已知子文件名（dist 里的 assets hash 是固定的）
            // 简化：扫描 index.html 里引用的资源，然后逐个拷贝
        }
    }

    /** 在 Folia dist/index.html 末尾注入 hook 脚本 + patch chunk 暴露 Zustand store */
    private void injectFoliaHooks(File distDir) {
        // 1) patch index.html：最前置注入 error capture + console 代理
        File indexHtml = new File(distDir, "index.html");
        if (indexHtml.exists()) {
            try {
                String orig = java.nio.file.Files.readString(indexHtml.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                if (!orig.contains("FOLIA_CAPTURE_PATCHED")) {
                    String headPatch = "<script>"
                        + "window.FOLIA_CAPTURE_PATCHED=true;"
                        + "window.addEventListener('error',function(e){try{alert('[FOLIA-ERR] '+e.message+' @ '+e.lineno);}catch(x){}});"
                        + "window.addEventListener('unhandledrejection',function(e){try{alert('[FOLIA-PROMISE] '+e.reason);}catch(x){}});"
                        + "var _origWgr=window.WebGLRenderingContext; delete window.WebGLRenderingContext;"
                        + "var _origWgr2=window.WebGL2RenderingContext; delete window.WebGL2RenderingContext;"
                        + "HTMLCanvasElement.prototype.getContext=(function(orig){return function(type,attrs){try{if(type==='webgl'||type==='experimental-webgl'||type==='webgl2'){return null;}if(type==='2d'){var r=orig.apply(this,arguments);if(this.__folia_hidden){this.style.display='block';}}return orig.apply(this,arguments);}catch(x){return null;}};})(HTMLCanvasElement.prototype.getContext);"
                        + "var _origFetch=window.fetch; window.fetch=function(url,opts){try{var s=typeof url==='string'?url:String(url||'');if(s.indexOf('update')>=0||s.indexOf('version')>=0||s.indexOf('api.github')>=0||s.indexOf('release')>=0){return Promise.reject(new Error('offline'));} }catch(x){} return _origFetch.apply(this,arguments);};"
                        + "var _FOLIA_VER='0.7.29';"
                        + "localStorage.setItem('folia_last_seen_guide_version',_FOLIA_VER);"
                        + "localStorage.setItem('folia_last_seen_ponder_onboarding_version',_FOLIA_VER);"
                        + "localStorage.setItem('playback_entry_view','player');"
                        + "localStorage.setItem('playback_entry_view_chosen','true');"
                        + "localStorage.setItem('library_suite_prompt_seen','true');"
                        + "localStorage.setItem('folia_skip_update_check','true');"
                        + "localStorage.setItem('auto_update','false');"
                        + "localStorage.setItem('check_update_on_start','false');"
                        + "localStorage.setItem('open_player_on_launch','true');"
                        + "localStorage.setItem('last_app_view','player');"
                        + "localStorage.setItem('visualizer_mode','classic');"
                        + "localStorage.setItem('visualizer_background_mode','latent');"
                        + "localStorage.setItem('appChrome','minimal');"
                        + "try{window.status='LS-DUMP:'+JSON.stringify({folia_last_seen_guide_version:localStorage.getItem('folia_last_seen_guide_version'),folia_last_seen_ponder_onboarding_version:localStorage.getItem('folia_last_seen_ponder_onboarding_version'),playback_entry_view_chosen:localStorage.getItem('playback_entry_view_chosen'),open_player_on_launch:localStorage.getItem('open_player_on_launch'),visualizer_mode:localStorage.getItem('visualizer_mode')});}catch(x){}"
                        + "document.addEventListener('DOMContentLoaded',function(){var s=document.getElementById('app-splash');if(s){s.remove();}});"
                        + "try{Object.defineProperty(navigator,'serviceWorker',{get:function(){return{register:function(){return Promise.reject(new Error('sw disabled'));addEventListener:function(){},getRegistrations:function(){return Promise.resolve([]);}isSupported:false};}});}catch(x){}"
                        + "var _oL=console.log,_oE=console.error;"
                        + "console.log=function(){try{_oL.apply(console,arguments);}catch(x){}window.status='LOG:'+Array.from(arguments).slice(0,3).map(function(a){return typeof a==='string'?a:JSON.stringify(a).slice(0,100);}).join(' ');};"
                        + "console.error=function(){try{_oE.apply(console,arguments);}catch(x){}window.status='ERR:'+Array.from(arguments).slice(0,3).map(function(a){return typeof a==='string'?a:JSON.stringify(a).slice(0,100);}).join(' ');};"
                        + "</script>";
                    String patched = orig.replaceFirst("<head>", "<head>" + headPatch);
                    java.nio.file.Files.writeString(indexHtml.toPath(), patched, java.nio.charset.StandardCharsets.UTF_8);
                    System.out.println("[Folia] index.html patched with error capture");
                }
            } catch (Exception e) { System.err.println("[Folia] patch index.html 失败: " + e.getMessage()); }
        }

        // 2) patch bootstrap chunk：暴露 playback store Y + patch skipsStartupExperience=true 跳过所有引导
        File bootstrapChunk = null;
        File assetsDir = new File(distDir, "assets");
        if (assetsDir.exists()) {
            for (File f : assetsDir.listFiles()) {
                if (f.getName().startsWith("bootstrap-")) { bootstrapChunk = f; break; }
            }
        }
        if (bootstrapChunk != null) {
            try {
                String orig = java.nio.file.Files.readString(bootstrapChunk.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                if (!orig.contains("FOLIA_BOOTSTRAP_PATCHED")) {
                    String patched = orig;
                    // patch 1: 暴露 playback store Y + 固定句柄 + 拦截 IDLE 写入。
                    // Folia 内部 effect/audio 事件会频繁把 playerState 写回 IDLE，导致 visualizer paused=true
                    // 隐藏歌词。每 500ms 外部拉回 PLAYING 抢不过，故在 store 源头包装 setState 强制过滤 IDLE。
                    patched = patched + "\n// FOLIA_BOOTSTRAP_PATCHED\n"
                        + "try{\n"
                        + "  if(typeof Y!=='undefined' && typeof Y.getState==='function'){\n"
                        + "    window.__foliaPb = Y;\n"
                        + "    window.__foliaPbDirect = Y;\n"
                        + "    var _origSetState = Y.setState.bind(Y);\n"
                        + "    Y.setState = function(p,a){\n"
                        + "      var q=p;\n"
                        + "      if(window.__foliaForcePlaying && q && typeof q==='object' && q.playerState==='IDLE'){\n"
                        + "        q=Object.assign({},q,{playerState:'PLAYING',isLoadingToPlay:false});\n"
                        + "      }\n"
                        + "      return _origSetState(q,a);\n"
                        + "    };\n"
                        + "    console.log('[Folia-PB] bootstrap Y exposed + setState wrapped');\n"
                        + "  }\n"
                        + "}catch(e){console.error('[Folia-PB] patch err '+e.message);}\n";
                    java.nio.file.Files.writeString(bootstrapChunk.toPath(), patched, java.nio.charset.StandardCharsets.UTF_8);
                    System.out.println("[Folia] bootstrap chunk patched");
                }
            } catch (Exception e) { System.err.println("[Folia] patch bootstrap 失败: " + e.getMessage()); }
        } else {
            System.err.println("[Folia] bootstrap chunk 没找到！");
        }

        // 3) patch 所有 Store chunk + motionSignals chunk：解析 export block，把每个导出变量暴露到 window
        if (assetsDir.exists()) {
            for (File f : assetsDir.listFiles()) {
                String name = f.getName();
                if (!name.endsWith(".js")) continue;
                if (!name.contains("Store") && !name.contains("motionSignals")) continue;
                try {
                    String orig = java.nio.file.Files.readString(f.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                    if (orig.contains("FOLIA_EXPORTS_PATCHED")) continue;
                    int exportIdx = orig.lastIndexOf("export{");
                    if (exportIdx < 0) continue;
                    int braceEnd = orig.indexOf("}", exportIdx);
                    if (braceEnd < 0) continue;
                    String exportBody = orig.substring(exportIdx + 7, braceEnd);
                    // 解析本地变量名：a, i as c, u as i → 取 as 前的名字
                    java.util.Set<String> localNames = new java.util.LinkedHashSet<>();
                    for (String part : exportBody.split(",")) {
                        String trimmed = part.trim();
                        if (trimmed.isEmpty()) continue;
                        String local = trimmed.contains(" as ") ? trimmed.substring(0, trimmed.indexOf(" as ")).trim() : trimmed;
                        if (!local.isEmpty() && local.matches("[a-zA-Z_$][a-zA-Z0-9_$]*")) {
                            localNames.add(local);
                        }
                    }
                    StringBuilder expose = new StringBuilder();
                    for (String var : localNames) {
                        expose.append("try{window.__folia_exports_").append(var).append("=").append(var).append(";}catch(x){}\n");
                    }
                    String patched = orig.substring(0, exportIdx)
                        + "// FOLIA_EXPORTS_PATCHED\n" + expose.toString()
                        + orig.substring(exportIdx);
                    java.nio.file.Files.writeString(f.toPath(), patched, java.nio.charset.StandardCharsets.UTF_8);
                    System.out.println("[Folia] patched " + name + " (" + localNames.size() + " exports)");
                } catch (Exception e) {
                    System.err.println("[Folia] patch " + name + " 失败: " + e.getMessage());
                }
            }
        }
    }

    /**
     * 供 Folia 注入用：从主播放器 lyricView 读取当前歌词，导出为 JSON 数组。
     * 时间单位输出为毫秒（- Folia 注入 JS 里会 /1000 转成秒）。
     * 关键：必须从 lyricView 读，而不是 LyricRendererFX.getLyricsAsJson()——
     * 后者是 3D 悬浮窗自己的 lines，只有开启 3D 歌词才有数据，未开启时恒为 []（导致"无音轨"）。
     */
    private String foliaLyricsJson() {
        StringBuilder sb = new StringBuilder("[");
        try {
            List<LyricView.LyricLine> ls = (lyricView != null) ? lyricView.getLines() : null;
            if (ls != null) {
                boolean first = true;
                for (LyricView.LyricLine l : ls) {
                    if (l == null) continue;
                    if (!first) sb.append(",");
                    first = false;
                    String text = l.text == null ? "" : l.text
                            .replace("\\", "\\\\").replace("\"", "\\\"")
                            .replace("\n", "\\n").replace("\r", "");
                    // LyricView 的 start/end 是秒，这里输出毫秒（×1000），对齐全项目注入 JS 的 /1000
                    sb.append("{\"text\":\"").append(text).append("\"")
                      .append(",\"start\":").append(Math.round(l.start * 1000.0))
                      .append(",\"end\":").append(Math.round(l.end * 1000.0))
                      .append("}");
                }
            }
        } catch (Exception e) {
            System.out.println("[Folia] foliaLyricsJson 异常: " + e.getMessage());
        }
        sb.append("]");
        return sb.toString();
    }

    /** 在歌单缓存里按 bvid 找条目（Folia 切歌时可直接复用已知标题/作者）。 */
    private FavVideo findKnownVideo(String bvid) {
        if (bvid == null) return null;
        try {
            // 先查当前播放列表，再兜底扫描所有已加载过的歌单（当前列表可能已切走）
            FavVideo hit = matchVideo(getCurrentPlaylist(), bvid);
            if (hit != null) return hit;
            for (List<FavVideo> l : folderVideoCache.values()) {
                hit = matchVideo(l, bvid);
                if (hit != null) return hit;
            }
            for (List<FavVideo> l : favCache.values()) {
                hit = matchVideo(l, bvid);
                if (hit != null) return hit;
            }
            return matchVideo(syncedVideos, bvid);
        } catch (Exception ignored) {}
        return null;
    }

    private static FavVideo matchVideo(List<FavVideo> list, String bvid) {
        if (list == null) return null;
        for (FavVideo v : list) {
            if (v != null && bvid.equals(v.bvid)) return v;
        }
        return null;
    }

    /** 元数据补齐后回写所有歌单缓存，让 /api/state 的 playQueue 也带上真实歌名/作者。 */
    private void updateKnownVideo(String bvid, String title, String upName) {
        if (bvid == null) return;
        try {
            for (List<FavVideo> l : folderVideoCache.values()) {
                if (l == null) continue;
                for (FavVideo v : l) {
                    if (v != null && bvid.equals(v.bvid)) {
                        if (title != null && !title.isEmpty()) v.title = title;
                        if (upName != null && !upName.isEmpty()) v.upName = upName;
                    }
                }
            }
            if (syncedVideos != null) {
                for (FavVideo v : syncedVideos) {
                    if (v != null && bvid.equals(v.bvid)) {
                        if (title != null && !title.isEmpty()) v.title = title;
                        if (upName != null && !upName.isEmpty()) v.upName = upName;
                    }
                }
            }
        } catch (Exception ignored) {}
    }

    /**
     * 供 Folia 注入用：把当前播放列表（getCurrentPlaylist）全部歌曲导出成 Folia SongResult JSON 数组。
     * 这样 Folia 的播放队列里有完整列表，而不是只有当前一首。
     */
    private String foliaPlaylistJson() {
        StringBuilder sb = new StringBuilder("[");
        try {
            List<FavVideo> list = getPlayingQueue();
            if (list != null) {
                boolean first = true;
                for (FavVideo v : list) {
                    if (v == null) continue;
                    if (!first) sb.append(",");
                    first = false;
                    String rawTitle = (v.title != null && !v.title.isEmpty()) ? v.title : v.bvid;
                    String rawArtist = (v.upName != null && !v.upName.isEmpty()) ? v.upName : "未知歌手";
                    String title = foliaJsStr(rawTitle);
                    String artist = foliaJsStr(rawArtist);
                    String id = foliaJsStr(v.bvid);
                    long durMs = Math.max(0, (long) v.duration * 1000L);
                    sb.append("{\"id\":\"").append(id).append("\",")
                      .append("\"name\":\"").append(title).append("\",")
                      .append("\"artists\":[{\"id\":\"").append(artist).append("\",\"name\":\"").append(artist).append("\"}],")
                      .append("\"album\":{\"id\":\"\",\"name\":\"\",\"coverUrl\":null},")
                      .append("\"durationMs\":").append(durMs)
                      .append("}");
                }
            }
        } catch (Exception e) {
            System.out.println("[Folia] foliaPlaylistJson 异常: " + e.getMessage());
        }
        sb.append("]");
        return sb.toString();
    }

    /** Folia SPA 渲染完后，把我们的歌词/封面/元数据注入 Zustand store */
    private void injectFoliaPlaybackData() {
        if (foliaEngine == null) return;
        try {
            // 0) 先扫描 __folia_exports_* 找到所有 Zustand store，强制 view=player
            String js0 = "(function(){"
                + "var stores=[],names=[];"
                + "for(var k in window){"
                + "  if(k.indexOf('__folia_exports_')!==0)continue;"
                + "  try{var v=window[k];if(v&&typeof v.getState==='function'&&typeof v.setState==='function'){stores.push(v);names.push(k);}}"
                + "  catch(x){}"
                + "}"
                + "var foundPb=false,foundView=false,pbCandName='',viewCandName='',pbSt=null,viewSt=null;"
                + "for(var i=0;i<stores.length;i++){"
                + "  var st=stores[i].getState();"
                + "  if(!foundPb&&'playerState' in st&&'lyrics' in st){window.__foliaPb=stores[i];foundPb=true;pbCandName=names[i];pbSt=st;}"
                + "  if(!foundView&&'view' in st&&'setView' in st){window.__foliaViewStore=stores[i];foundView=true;viewCandName=names[i];viewSt=st;}"
                + "}"
                + "var lines=[];"
                + "lines.push('TOTAL='+stores.length);"
                + "for(var i=0;i<stores.length;i++){"
                + "  try{"
                + "    var s=stores[i].getState();"
                + "    var k=Object.keys(s);"
                + "    lines.push('#'+i+' '+names[i]+' keys=['+k.slice(0,12).join(',')+']');"
                + "  }catch(x){lines.push('#'+i+' '+names[i]+' ERR='+x.message);}"
                + "}"
                + "var r=lines.join('\\n');"
                + "if(foundPb){r+='\\nPB_NAME='+pbCandName;}"
                + "else{r+='\\nPB_NOT_FOUND_IN_EXPORTS';}"
                + "if(foundView){r+='\\nVIEW_NAME='+viewCandName+' curView='+viewSt.view;}"
                + "if(foundView){try{var vs=window.__foliaViewStore.getState();if(vs.view!=='player'){vs.setView('player');r+=' forced=player';}}catch(x){r+=' setViewErr='+x.message;}}"
                + "return r;"
                + "})();";
            Object r0 = foliaEngine.executeScript(js0);
            System.out.println("[Folia-SCAN]\n" + r0);

            // 从主播放器 lyricView 读歌词（3D 悬浮窗的 LyricRendererFX.lines 未开 3D 时为空）
            String jsonLyrics = foliaLyricsJson();
            // 整个播放列表（当前收藏夹全部歌曲），注入 Folia 的 playQueue（Base64 安全编码）
            String jsonPlaylist = foliaPlaylistJson();
            String playlistB64 = Base64.getEncoder().encodeToString(jsonPlaylist.getBytes(StandardCharsets.UTF_8));
            // 第一步：dump 完整状态 + DOM
            String js1 = "(function(){"
                + "const pb = window.__foliaPb; if(!pb) return 'NO_PB';"
                + "const st = pb.getState();"
                + "var result={};"
                + "result.visualizer_mode = localStorage.getItem('visualizer_mode');"
                + "result.visualizer_background_mode = localStorage.getItem('visualizer_background_mode');"
                + "result.appChrome = localStorage.getItem('appChrome');"
                + "result.playerState = st.playerState;"
                + "result.lyricsType = typeof st.lyrics;"
                + "result.lyricsIsObj = st.lyrics && typeof st.lyrics==='object';"
                + "result.lyricsLinesLen = st.lyrics && st.lyrics.lines ? st.lyrics.lines.length : -1;"
                + "result.lyricsFirst3 = st.lyrics && st.lyrics.lines ? st.lyrics.lines.slice(0,3) : null;"
                + "result.currentSong = st.currentSong;"
                + "result.duration = st.duration;"
                + "result.playQueueLen = st.playQueue ? st.playQueue.length : -1;"
                + "result.isLoadingToPlay = st.isLoadingToPlay;"
                + "result.view = window.__foliaViewStore ? window.__foliaViewStore.getState().view : 'no-view-store';"
                + "result.domBodySnippet = document.body ? document.body.innerHTML.substring(0,600).replace(/\\s+/g,' ') : 'NO_BODY';"
                + "result.rootChildren = document.getElementById('root') ? document.getElementById('root').children.length : -1;"
                + "return JSON.stringify(result);"
                + "})();";
            Object r1 = foliaEngine.executeScript(js1);
            System.out.println("[Folia-DOM] before patch: " + r1);

            // DEBUG: 打印 jsonLyrics 长度和前后片段 + js2 长度
            System.out.println("[Folia-DEBUG] jsonLyrics length=" + (jsonLyrics != null ? jsonLyrics.length() : 0));
            if (jsonLyrics != null && jsonLyrics.length() > 0) {
                System.out.println("[Folia-DEBUG] jsonLyrics first80=" + jsonLyrics.substring(0, Math.min(80, jsonLyrics.length())).replace("\n", "\\n").replace("\r", "\\r"));
                System.out.println("[Folia-DEBUG] jsonLyrics last80=" + jsonLyrics.substring(Math.max(0, jsonLyrics.length() - 80)).replace("\n", "\\n").replace("\r", "\\r"));
            }

            // 第二步：Base64 安全编码歌词（杜绝任何特殊字符破坏 JS 语法）
            String lyricsB64 = jsonLyrics != null
                ? Base64.getEncoder().encodeToString(jsonLyrics.getBytes(StandardCharsets.UTF_8))
                : "";

            // 第三步：渐进 patch（step1 基础状态 → step2 元数据 → step3 歌词）
            String js2 = "(function(){"
                + "var pb = window.__foliaPbDirect || window.__foliaPb; if(!pb) return 'NO_PB';"
                + "window.__foliaForcePlaying = true;"
                + "var _snap=function(tag){"
                + "  try{"
                + "    var root=document.getElementById('root');"
                + "    window.status='STEP-'+tag+':'+JSON.stringify({root:root?root.children.length:-1,pb:pb.getState().playerState});"
                + "  }catch(x){window.status='STEP-'+tag+'-ERR:'+x.message;}"
                + "};"
                + "_snap('before');"
                // PlayerState 是字符串枚举 IDLE/PLAYING/PAUSED（全大写），小写 'playing' 会让
                // displayPlayerState 永远 !== PLAYING → visualizer 一直处于 paused。
                // 同时必须清空 transitionDisplay：selectDisplayLyrics 优先取它，若残留非 null，
                // 我们注入的 lyrics 会被 transitionDisplay.lyrics(null) 完全遮蔽 → "无音轨"。
                // JavaFX WebEngine 无法创建 media player（Could not create player!），给 <audio> 设 src
                // 只会触发 error→把 currentTime/currentLineIndex 搅乱、时间乱跳、歌词不显示。
                // 因此不设 audioSrc，让 Folia 专注显示歌词/封面，进度由 Java 侧墙钟驱动。
                + "pb.setState({playerState:'PLAYING',audioSrc:'http://localhost:" + foliaHttpPort + "/__audio',playQueue:[],activePlaybackContext:'local',"
                + "isLoadingToPlay:false,transitionDisplay:null,transitionEnd:null,playbackRoute:'web'});"
                + "_snap('s1-immediate');"
                + "setTimeout(function(){"
                + "  _snap('s1-150ms');"
                + "  var meta=" + currentSongMetaJsonSafe() + ";"
                + "  if(typeof meta==='string')meta=null;"
                + "  var queue=[];"
                + "  try{var qb=atob('" + playlistB64 + "');var qbytes=new Uint8Array(qb.length);"
                + "for(var qi=0;qi<qb.length;qi++)qbytes[qi]=qb.charCodeAt(qi);"
                + "queue=JSON.parse(new TextDecoder('utf-8').decode(qbytes));}catch(e){}"
                + "  if(!(queue instanceof Array)||!queue.length)queue=(meta&&typeof meta==='object')?[meta]:[];"
                + "  pb.setState({currentSong:meta,duration:(meta&&meta.durationMs||0)/1000,"
                + "cachedCoverUrl:(meta&&meta.album&&meta.album.coverUrl)||null,"
                + "playQueue:queue,isFmMode:false});"
                + "  _snap('s2-immediate');"
                + "  setTimeout(function(){"
                + "    _snap('s2-200ms');"
                + "    var b64='" + lyricsB64 + "';"
                + "    var rawLines=[];"
                + "    try{"
                + "      var _bin=atob(b64);"
                + "      var _bytes=new Uint8Array(_bin.length);"
                + "      for(var _i=0;_i<_bin.length;_i++)_bytes[_i]=_bin.charCodeAt(_i);"
                + "      var _decoded=new TextDecoder('utf-8').decode(_bytes);"
                + "      rawLines=JSON.parse(_decoded);"
                + "    }catch(e){}"
                + "    var foliaLyrics={lines:rawLines.map(function(l){"
                + "      var st=(l.start||0)/1000;"
                + "      var et=Math.max((l.end||(l.start+5000))/1000,st+0.5);"
                + "      var txt=l.text||'';"
                // 补完整 renderHints（Folia 原生 createLyricsSetter 会做这一步，外部 setState 绕过了它，
                // 缺字段会导致逐字布局/高亮异常）。
                + "      var w=[{text:txt,startTime:st,endTime:et}];"
                + "      var rh={rawDuration:et-st,timingClass:'normal',renderEndTime:et,lineTransitionMode:'normal',wordRevealMode:'normal'};"
                + "      return {startTime:st,endTime:et,fullText:txt,words:w,renderHints:rh};"
                + "    })};"
                // 设权威标记 lyricsSource='imported'：否则 Folia 的自动歌词匹配 / onLyrics 会覆盖我们注入的词。
                + "    var cur=pb.getState().currentSong;"
                + "    if(cur){"
                + "      var ns={lyricsSource:'imported',importedLyrics:foliaLyrics,importedLyricsName:'Folia External',"
                + "              hasOnlineOverride:false};"
                + "      pb.setState({lyrics:foliaLyrics,activeLocalLyricsSource:'local',currentLineIndex:0,handoffLineIndex:0,"
                + "                   currentSong:Object.assign({},cur,{onlineLyricsState:ns})});"
                + "    }else{"
                + "      pb.setState({lyrics:foliaLyrics,activeLocalLyricsSource:'local',currentLineIndex:0,handoffLineIndex:0});"
                + "    }"
                + "    _snap('s3-immediate');"
                + "    setTimeout(function(){"
                + "      _snap('s3-500ms');"
                + "      // 轮询等 <audio> render 出来后 play()"
                + "      var tries=0;"
                + "      var tryPlay=function(){"
                + "        tries++;"
                + "        var decks=document.querySelectorAll('audio[data-playback-deck]');"
                + "        if(decks.length>0){"
                + "          for(var i=0;i<decks.length;i++){"
                + "            try{decks[i].currentTime=0;decks[i].play().catch(function(){});}catch(x){}"
                + "          }"
                + "          console.log('[Folia] AUDIO-PLAYED decks='+decks.length);"
                + "          return;"
                + "        }"
                + "        if(tries<30) setTimeout(tryPlay,100);"
                + "      };"
                + "      setTimeout(tryPlay,300);"
                + "    },500);"
                + "  },300);"
                + "},600);"
                + "return 'PROGRESSIVE';"
                + "})();";
            System.out.println("[Folia-DEBUG] js2 length=" + js2.length() + " first100=" + js2.substring(0, Math.min(100, js2.length())).replace("\n", "\\n"));
            Object r2 = foliaEngine.executeScript(js2);
            System.out.println("[Folia-PB] progressive patch: " + r2);

            // 验证：歌词在 step3（600+300ms）才注入，必须延迟到那之后读，否则读到的是空。
            // 同时按 visualizer 的真实路径检查 displayLyrics（优先取 transitionDisplay.lyrics）。
            new Thread(() -> {
                try { Thread.sleep(1500); } catch (InterruptedException e) { return; }
                javafx.application.Platform.runLater(() -> {
                    if (foliaEngine == null) return;
                    try {
                        String verifyJs = "(function(){"
                            + "var pb=window.__foliaPbDirect||window.__foliaPb; if(!pb) return 'NO_PB';"
                            + "var s=pb.getState();"
                            + "var ly=s.lyrics;"
                            + "var lines=ly&&ly.lines?ly.lines:null;"
                            + "var firstLine=lines&&lines[0]?lines[0]:null;"
                            // visualizer 实际读的是 selectDisplayLyrics：transitionDisplay 非 null 时遮蔽 lyrics
                            + "var disp=s.transitionDisplay?s.transitionDisplay.lyrics:ly;"
                            + "var dispLines=disp&&disp.lines?disp.lines:null;"
                            + "return JSON.stringify({"
                            + "  hasLyrics:!!ly,"
                            + "  linesLen:lines?lines.length:-1,"
                            + "  hasTransition:!!s.transitionDisplay,"
                            + "  displayLinesLen:dispLines?dispLines.length:-1,"
                            + "  firstLine:firstLine?{startTime:firstLine.startTime,endTime:firstLine.endTime,fullText:firstLine.fullText,hasWords:!!firstLine.words,wordsLen:firstLine.words?firstLine.words.length:0}:null,"
                            + "  currentLineIndex:s.currentLineIndex,"
                            + "  playerState:s.playerState,"
                            + "  hasAudioSrc:!!s.audioSrc,"
                            + "  playQueueLen:s.playQueue?s.playQueue.length:-1"
                            + "});"
                            + "})();";
                        Object verify = foliaEngine.executeScript(verifyJs);
                        System.out.println("[Folia-VERIFY] " + verify);
                    } catch (Exception ex) {
                        System.err.println("[Folia-VERIFY] 异常: " + ex.getMessage());
                    }
                });
            }, "FoliaVerify").start();

            // 进度/状态维持线程：始终启动。
            // Folia 接管声音后，audio 若无法播放（WebEngine 媒体限制），playerState 会被改回 IDLE
            // 导致歌词不显示，且进度停滞。此线程持续维持 PLAYING 并按墙钟推算进度，保证歌词正常滚动。
            new Thread(() -> {
                try { Thread.sleep(800); } catch (InterruptedException e) { return; }
                javafx.application.Platform.runLater(this::startFoliaProgressSync);
            }, "FoliaProgressSync").start();
        } catch (Exception ex) {
            System.err.println("[Folia] injectFoliaPlaybackData 异常: " + ex.getMessage());
            ex.printStackTrace();
        }
    }

    /** 安全地把当前播放歌曲元数据转成 Folia SongResult 结构（供 Folia 注入用） */
    private String currentSongMetaJsonSafe() {
        // Folia SongResult: { id, name, artists:[{id,name}], album:{id,name,coverUrl}, durationMs }
        // 之前返回空壳（无 name/artists），导致 Folia 显示 "无音轨" + "ui.unknownArtist"。
        try {
            String title = currentResolvedTitle;
            if (title == null || title.trim().isEmpty()) title = currentTitleKey;
            if (title == null || title.trim().isEmpty()) title = currentBvid;
            if (title == null) title = "";
            String artist = "";
            if (currentFavVideo != null && currentFavVideo.upName != null) artist = currentFavVideo.upName;
            else if (leftArtist != null && leftArtist.getText() != null) {
                String t = leftArtist.getText();
                if (!"加载中...".equals(t) && !t.isEmpty()) artist = t;
            }
            String id = currentBvid != null ? currentBvid : ("folia-" + Math.abs(title.hashCode()));
            long durationMs = Math.max(0, (long) lastKnownTotal);
            // 封面 URL：优先用 loadAndSetCover 缓存的；没缓存到就兜底同步取一次（本方法在 Folia 注入后台线程调用）
            String coverUrl = foliaCoverUrl;
            if (coverUrl == null && currentBvid != null && !currentBvid.isEmpty()) {
                coverUrl = fetchVideoCoverPic(currentBvid);
                if (coverUrl != null) foliaCoverUrl = coverUrl;
            }
            String coverJson = coverUrl != null ? "\"" + foliaJsStr(coverUrl) + "\"" : "null";

            StringBuilder sb = new StringBuilder("{");
            sb.append("\"id\":\"").append(foliaJsStr(id)).append("\",");
            sb.append("\"name\":\"").append(foliaJsStr(title)).append("\",");
            sb.append("\"artists\":[{").append("\"id\":\"").append(foliaJsStr(artist)).append("\",")
              .append("\"name\":\"").append(foliaJsStr(artist)).append("\"}],");
            sb.append("\"album\":{").append("\"id\":\"\",\"name\":\"\",\"coverUrl\":").append(coverJson).append("},");
            sb.append("\"durationMs\":").append(durationMs);
            sb.append("}");
            return sb.toString();
        } catch (Exception e) { return "null"; }
    }

    /** Folia 注入用的极简 JS 字符串转义 */
    private static String foliaJsStr(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "").replace("\t", " ");
    }

    /** 从 JSON 字符串里取指定 key 的字符串值（极简实现，只支持简单键值对） */
    private static String extractJsonStr(String json, String key) {
        if (json == null || json.isEmpty()) return null;
        String pat = "\"" + java.util.regex.Pattern.quote(key) + "\"\\s*:\\s*\"";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(pat).matcher(json);
        if (!m.find()) return null;
        int valStart = m.end();  // 直接用 matcher.end() 跳过 pattern 匹配
        StringBuilder sb = new StringBuilder();
        for (int i = valStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char n = json.charAt(i + 1);
                // 标准 JSON 的 Unicode 转义（反斜杠 + u + 4 位十六进制）直接还原成字符。
                // 否则接口标题里的 u003c 转义会被吞成 "u003c"，搜索高亮标签就露出代码。
                if ((n == 'u' || n == 'U') && i + 5 < json.length()) {
                    try {
                        sb.append((char) Integer.parseInt(json.substring(i + 2, i + 6), 16));
                        i += 5;
                        continue;
                    } catch (NumberFormatException ignored) {}
                }
                sb.append(n);
                i++;
                continue;
            }
            if (c == '"') return sb.toString();
            sb.append(c);
        }
        return null;
    }

    /** 从 JSON 字符串里取指定 key 的 double 值 */
    private static double extractJsonDouble(String json, String key) {
        if (json == null) return 0;
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\"" + key + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").matcher(json);
            if (m.find()) return Double.parseDouble(m.group(1));
        } catch (Exception ignored) {}
        return 0;
    }

    /** 检测本机可用的浏览器可执行文件路径（Windows 常见路径） */
    private static String detectBrowserExecutable() {
        String[] candidates = {
            // Chrome
            "C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe",
            "C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe",
            System.getenv("LOCALAPPDATA") + "\\Google\\Chrome\\Application\\chrome.exe",
            // Edge
            "C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe",
            "C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe",
            System.getenv("PROGRAMFILES(X86)") + "\\Microsoft\\Edge\\Application\\msedge.exe",
            // Firefox
            "C:\\Program Files\\Mozilla Firefox\\firefox.exe",
            "C:\\Program Files (x86)\\Mozilla Firefox\\firefox.exe",
            // Opera
            "C:\\Program Files\\Opera\\launcher.exe",
        };
        for (String p : candidates) {
            if (p != null && new File(p).exists()) return p;
        }
        return null;
    }

    /** 每秒同步播放器进度到 Folia Zustand store */
    private Thread foliaProgressThread = null;
    private volatile boolean foliaProgressRunning = false;
    private int foliaProgressTick = 0;
    private void startFoliaProgressSync() {
        if (foliaProgressRunning) return;
        foliaProgressRunning = true;
        foliaProgressThread = new Thread(() -> {
            while (foliaProgressRunning && foliaEngine != null && foliaStage != null && foliaStage.isShowing()) {
                try {
                    javafx.application.Platform.runLater(() -> {
                        if (foliaEngine == null) return;
                        foliaProgressTick++;
                        // Folia 接管声音：优先读 <audio>.currentTime；WebEngine 若无法解码 mp3，
                        // 则按打开时刻 + 墙钟推算进度，保证歌词继续滚动、PLAYING 状态不被改回 IDLE。
                        double fallbackSec = foliaPrevProgressMs / 1000.0
                                + (System.currentTimeMillis() - foliaOpenWallTime) / 1000.0;
                        double pSec = (foliaOwningAudio) ? fallbackSec : (PlayerApp.this.lastProgressMs / 1000.0);
                        if (foliaOwningAudio) {
                            try {
                                Object at = foliaEngine.executeScript(
                                    "(function(){var a=document.querySelector('audio');"
                                    + "return (a&&isFinite(a.currentTime)&&a.currentTime>0)?a.currentTime:-1;})();");
                                if (at instanceof Number && ((Number) at).doubleValue() > 0)
                                    pSec = ((Number) at).doubleValue();
                            } catch (Exception ignore) {}
                        }
                        final double pSecFinal = pSec;
                        final double progressMs = pSec * 1000.0;
                        try {
                            if (foliaProgressTick <= 3) {
                                String diag = foliaEngine.executeScript(
                                    "(function(){"
                                    + "var mvs=[];"
                                    + "for(var k in window){"
                                    + "  if(k.indexOf('__folia_exports_')!==0)continue;"
                                    + "  try{var v=window[k];"
                                    + "    if(v&&typeof v.set==='function'&&typeof v.get==='function'&&typeof v.get()==='number'){mvs.push(k);}}"
                                    + "  catch(x){}"
                                    + "}"
                                    + "return JSON.stringify({mvCount:mvs.length, mvKeys:mvs.slice(0,5)});"
                                    + "})();"
                                ).toString();
                                System.out.println("[Folia-MV] tick#" + foliaProgressTick + " " + diag);
                            }
                            foliaEngine.executeScript(
                                "(function(){"
                                + "const pb = window.__foliaPbDirect||window.__foliaPb;"
                                + "if(pb){"
                                + "  const s = pb.getState();"
                                + "  const patch = {};"
                                + "  if(s.hasOwnProperty('progress')) patch.progress = " + pSecFinal + ";"
                                + "  if(s.hasOwnProperty('currentTime')) patch.currentTime = " + pSecFinal + ";"
                                + "  if(s.hasOwnProperty('elapsed')) patch.elapsed = " + progressMs + ";"
                                // 持续维持 PLAYING + 无 transition：Folia 内部 effect 可能把状态改回 IDLE
                                // 或写入 transitionDisplay 遮蔽歌词，每帧拉回保证 visualizer 一直有 activeLine。
                                + "  if(s.playerState!=='PLAYING') patch.playerState='PLAYING';"
                                + "  if(s.transitionDisplay) patch.transitionDisplay=null;"
                                // 按进度算出当前行并维持：stage/播放 effect 会把 currentLineIndex 改成 -1，
                                // 一旦 -1 → activeLine=lines[-1]=null → classic visualizer 不渲染歌词。
                                + "  var ls=s.lyrics&&s.lyrics.lines?s.lyrics.lines:null;"
                                + "  if(ls&&ls.length){var idx=0;for(var i=0;i<ls.length;i++){if(ls[i].startTime<=" + pSecFinal + ")idx=i;else break;}"
                                + "    if(s.currentLineIndex!==idx) patch.currentLineIndex=idx;}"
                                + "  if(Object.keys(patch).length) pb.setState(patch);"
                                + "}"
                                + "try{"
                                + "  for(var k in window){"
                                + "    if(k.indexOf('__folia_exports_')!==0)continue;"
                                + "    try{var v=window[k];"
                                + "      if(v&&typeof v.set==='function'&&typeof v.get==='function'&&typeof v.get()==='number'){v.set(" + pSecFinal + ");}}"
                                + "    catch(x){}"
                                + "  }"
                                + "}catch(x){}"
                                + "})();"
                            );
                        } catch (Exception ignored) {}
                    });
                    Thread.sleep(500);
                } catch (InterruptedException e) { break; }
            }
            foliaProgressRunning = false;
        }, "FoliaProgressSync");
        foliaProgressThread.setDaemon(true);
        foliaProgressThread.start();
    }

    /** 起一个临时 HttpServer serving 给定目录（随机端口，自动处理 SPA fallback） */
    private void startFoliaHttpServer(File rootDir) throws Exception {
        stopFoliaHttpServer();
        foliaHttpServer = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        foliaHttpServer.createContext("/", ex -> {
            try {
                String path = ex.getRequestURI().getPath();
                // 刷新浏览器存活心跳（每个请求都算，包括静态资源）
                foliaLastReqWallTime = System.currentTimeMillis();
                // 关闭上报后又有新请求 → 说明只是刷新/跳转，取消快速恢复
                if (foliaCloseReportedAt > 0) foliaCloseReportedAt = 0;

                // ==== 屏蔽 PWA：防止浏览器缓存 service worker 拦截新 dist 请求 ====
                // sw.js / registerSW.js / workbox-*.js / manifest.webmanifest 全部屏蔽
                if (path.equals("/sw.js") || path.equals("/registerSW.js") || path.equals("/manifest.webmanifest")
                        || path.startsWith("/workbox-") || path.endsWith(".webmanifest")) {
                    // registerSW.js 返回空脚本（阻止 SW 注册）；其他 404
                    if (path.equals("/registerSW.js")) {
                        byte[] emptyScript = "// PWA disabled by Java HttpServer (host mode)\n".getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().set("Content-Type", "application/javascript");
                        ex.sendResponseHeaders(200, emptyScript.length);
                        ex.getResponseBody().write(emptyScript);
                    } else {
                        ex.sendResponseHeaders(404, 0);
                    }
                    ex.getResponseBody().close();
                    return;
                }

                // ==== /api/state：Folia 原生 useHostSync 轮询的 host state ====
                // 极简模型：poll 只喂 metadata + commands，绝不返回 playing/currentTimeSec
                // Folia audio 是唯一的播放控制者
                if (path.equals("/api/state")) {
                    StringBuilder sb = new StringBuilder("{");
                    // ★ 关键：用 audioPlayer.getCurrentBvid() 而不是 PlayerApp.currentBvid
                    // PlayerApp.currentBvid 在 playBvid() 调用前就换了（早于文件就绪），
                    // 但 audioPlayer.getCurrentBvid() 只有在 startLocalMedia() 成功（文件已下载转码）才会更新。
                    // 这样 Folia 切歌时 /__audio 一定有文件可读，不会 404。
                    String bvid = (audioPlayer != null && audioPlayer.getCurrentBvid() != null)
                        ? audioPlayer.getCurrentBvid()
                        : (currentBvid != null ? currentBvid : "");
                    long now = System.currentTimeMillis();
                    if (now - lastFoliaStateLog > 2000) {
                        lastFoliaStateLog = now;
                        System.out.println("[Folia-state] playerBvid=" + bvid
                            + " file=" + (audioPlayer != null && audioPlayer.getCurrentAudioFile() != null
                                ? audioPlayer.getCurrentAudioFile().getName()
                                : "NULL")
                            + " size=" + (audioPlayer != null && audioPlayer.getCurrentAudioFile() != null
                                ? audioPlayer.getCurrentAudioFile().length() : 0));
                    }
                    sb.append("\"audioSrc\":\"http://localhost:").append(foliaHttpPort).append("/__audio?v=").append(bvid).append("\",");
                    sb.append("\"songId\":\"").append(foliaJsStr(bvid)).append("\",");
                    String title = currentResolvedTitle;
                    if (title == null || title.trim().isEmpty()) title = currentTitleKey;
                    if (title == null) title = "";
                    sb.append("\"title\":\"").append(foliaJsStr(title)).append("\",");
                    String artist = "";
                    if (currentFavVideo != null && currentFavVideo.upName != null) artist = currentFavVideo.upName;
                    else if (leftArtist != null && leftArtist.getText() != null) {
                        String t = leftArtist.getText();
                        if (!"加载中...".equals(t) && !t.isEmpty()) artist = t;
                    }
                    sb.append("\"artist\":\"").append(foliaJsStr(artist)).append("\",");
                    sb.append("\"durationMs\":").append(Math.max(0, (long) lastKnownTotal)).append(",");
                    if (foliaCoverUrl != null && !foliaCoverUrl.isEmpty()) {
                        sb.append("\"coverUrl\":\"").append(foliaJsStr(foliaCoverUrl)).append("\",");
                    }
                    try {
                        String jsonLyrics = foliaLyricsJson();
                        String lyricsB64 = jsonLyrics != null
                            ? Base64.getEncoder().encodeToString(jsonLyrics.getBytes(StandardCharsets.UTF_8))
                            : "";
                        sb.append("\"lyricsB64\":\"").append(lyricsB64).append("\",");
                    } catch (Exception e) {
                        sb.append("\"lyricsB64\":\"\",");
                    }
                    // playQueue：Java 歌单 → Folia queue
                    try {
                        String pq = foliaPlaylistJson();
                        sb.append("\"playQueue\":").append(pq).append(",");
                    } catch (Exception e) {
                        sb.append("\"playQueue\":[],");
                    }
                    // switching：主播放器正在切歌（新曲目已选定但文件尚未就绪）→ Folia 立即静音旧歌
                    boolean foliaSwitching = audioPlayer != null
                        && audioPlayer.getCurrentBvid() != null
                        && currentBvid != null
                        && !currentBvid.equals(audioPlayer.getCurrentBvid());
                    sb.append("\"switching\":").append(foliaSwitching).append(",");
                    // lyric offset (seconds → ms)：唯一需要同步给 Folia 的歌词状态
                    sb.append("\"lyricOffsetMs\":").append((long) (lyricSessionOffset * 1000.0));
                    sb.append("}");
                    byte[] jsonBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                    ex.getResponseHeaders().set("Cache-Control", "no-store");
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, jsonBytes.length);
                    ex.getResponseBody().write(jsonBytes);
                    ex.getResponseBody().close();
                    return;
                }

                // ==== POST /api/host-events：Folia 用户操作上报（play/pause/seek/lyricOffset）====
                // 极简模型：Folia 只在以下时机 POST
                //   songChange  — 用户在 Folia 里切歌（让 Java 下载新曲目）
                //   lyricOffset — 用户在 Folia 里改歌词偏移
                //   close       — 关闭浏览器前用 sendBeacon 上报最终进度/播放态
                if ("POST".equalsIgnoreCase(ex.getRequestMethod()) && path.equals("/api/host-events")) {
                    try {
                        int clen = ex.getRequestHeaders().getFirst("Content-Length") != null
                            ? Integer.parseInt(ex.getRequestHeaders().getFirst("Content-Length")) : 0;
                        byte[] body = new byte[clen];
                        ex.getRequestBody().read(body);
                        String json = new String(body, StandardCharsets.UTF_8);
                        System.out.println("[Folia-POST] body=" + json);

                        String type = extractJsonStr(json, "type");

                        final String evtType = type;
                        switch (evtType) {
                            case "close": {
                                // 关闭前上报：记录最终进度与播放态，watchdog 收到后 2.5s 内恢复主播放器
                                double sec = extractJsonDouble(json, "timeSec");
                                boolean playingFlag = java.util.regex.Pattern
                                    .compile("\"playing\"\\s*:\\s*true").matcher(json).find();
                                foliaCloseSec = sec;
                                foliaClosePlaying = playingFlag;
                                foliaCloseReportedAt = System.currentTimeMillis();
                                System.out.println("[Folia] 关闭上报: " + sec + "s, playing=" + playingFlag);
                                break;
                            }
                            case "lyricOffset": {
                                double offsetMs = extractJsonDouble(json, "offsetMs");
                                final long deltaMs = (long) (offsetMs - (long)(lyricSessionOffset * 1000.0));
                                final double newOffsetSec = offsetMs / 1000.0;
                                Platform.runLater(() -> {
                                    lyricSessionOffset = newOffsetSec;
                                    if (lyricView != null) {
                                        lyricView.applyOffset(deltaMs);
                                        updateOffsetLabel();
                                        saveSettings();
                                    }
                                });
                                break;
                            }
                            case "songChange": {
                                // ★ Folia 在自己界面里切了歌 → 通知 Java 下载转码 → /api/state 返回新 audioSrc → Folia 加载
                                String newBvid = extractJsonStr(json, "songId");
                                if (newBvid != null && !newBvid.isEmpty() && audioPlayer != null) {
                                    System.out.println("[Folia] Folia 切歌 → Java playBvid: " + newBvid
                                        + " (was " + currentBvid + ")");
                                    Platform.runLater(() -> {
                                        // 先 pause 旧播放（防御）
                                        if (audioPlayer.isPlaying()) audioPlayer.pause();
                                        currentBvid = newBvid;
                                        // 先在歌单里找已知标题/作者，找不到再用 bvid 占位
                                        FavVideo known = findKnownVideo(newBvid);
                                        currentFavVideo = known;
                                        String knownTitle = (known != null && known.title != null && !known.title.isEmpty())
                                            ? known.title : newBvid;
                                        String knownUp = (known != null && known.upName != null && !known.upName.isEmpty())
                                            ? known.upName : null;
                                        applyLeftTitle(newBvid, knownTitle);
                                        leftArtist.setText(knownUp != null ? knownUp : "加载中...");
                                        System.out.println("[Folia] 切歌 UI: bvid=" + newBvid
                                            + " known=" + (known != null)
                                            + " title=" + knownTitle
                                            + " up=" + knownUp);
                                        leftTime.setText("0:00 / --:--");
                                        progressSlider.setMax(1); progressSlider.setValue(0);
                                        loadAndSetCover(newBvid);
                                        // 触发下载转码——完成后 startLocalMedia 会更新 audioPlayer.getCurrentBvid()
                                        audioPlayer.playBvid(newBvid);
                                        // 标题/作者未知时后台补全（与启动恢复走同一套 fetchVideoMeta）
                                        boolean needTitle = newBvid.equals(currentResolvedTitle);
                                        boolean needUp = knownUp == null;
                                        if (needTitle || needUp) {
                                            new Thread(() -> {
                                                FavVideo meta = fetchVideoMeta(newBvid);
                                                Platform.runLater(() -> {
                                                    if (!newBvid.equals(currentBvid)) return; // 期间又切歌了
                                                    if (meta != null) {
                                                        if (meta.title != null && !meta.title.isEmpty()) {
                                                            applyLeftTitle(newBvid, meta.title);
                                                        }
                                                        if (meta.upName != null && !meta.upName.isEmpty()) {
                                                            leftArtist.setText(meta.upName);
                                                        }
                                                        if (meta.durationStr() != null) {
                                                            leftTime.setText("0:00 / " + meta.durationStr());
                                                        }
                                                        // 回写歌单缓存，Folia 队列下次 poll 会带上真实歌名/作者
                                                        updateKnownVideo(newBvid, meta.title, meta.upName);
                                                    } else if (needUp) {
                                                        leftArtist.setText("B 站视频");
                                                    }
                                                    // 标题异步拿到后再搜歌词（早了会拿 BV 号去搜）
                                                    loadLyricForCurrent();
                                                });
                                            }, "folia-meta").start();
                                        } else {
                                            loadLyricForCurrent();
                                        }
                                    });
                                }
                                break;
                            }
                            default:
                                break;
                        }

                        byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                        ex.getResponseHeaders().set("Content-Type", "application/json");
                        ex.sendResponseHeaders(200, ok.length);
                        ex.getResponseBody().write(ok);
                        ex.getResponseBody().close();
                        return;
                    } catch (Exception e) {
                        System.err.println("[Folia] host-event 解析失败: " + e.getMessage());
                        try { ex.sendResponseHeaders(400, 0); ex.getResponseBody().close(); } catch (Exception ignored) {}
                        return;
                    }
                }

                // ==== /api/folia-debug：Folia 侧诊断信息 POST 回来 → Java 控制台打印 ====
                if ("POST".equalsIgnoreCase(ex.getRequestMethod()) && path.equals("/api/folia-debug")) {
                    try {
                        int clen = ex.getRequestHeaders().getFirst("Content-Length") != null
                            ? Integer.parseInt(ex.getRequestHeaders().getFirst("Content-Length")) : 0;
                        byte[] body = new byte[clen];
                        ex.getRequestBody().read(body);
                        String json = new String(body, StandardCharsets.UTF_8);
                        System.out.println("[Folia-DEBUG] " + json);
                        byte[] ok = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                        ex.sendResponseHeaders(200, ok.length);
                        ex.getResponseBody().write(ok);
                        ex.getResponseBody().close();
                        return;
                    } catch (Exception e) {
                        try { ex.sendResponseHeaders(400, 0); ex.getResponseBody().close(); } catch (Exception ignored) {}
                        return;
                    }
                }

                // Folia 接管声音：把当前本地音频文件以 HTTP 暴露（<audio crossOrigin> 需要 CORS 头）
                if (path.equals("/__audio")) {
                    File audio = (audioPlayer != null) ? audioPlayer.getCurrentAudioFile() : null;
                    long now = System.currentTimeMillis();
                    // 限流日志：每秒最多打印一条（但 404 时单独打印不限流）
                    if (now - lastFoliaAudioLog > 1000) {
                        lastFoliaAudioLog = now;
                        String range = ex.getRequestHeaders().getFirst("Range");
                        System.out.println("[Folia-__audio] " + ex.getRequestMethod()
                            + (range != null ? " range=" + range : "")
                            + " playerBvid=" + (audioPlayer != null ? audioPlayer.getCurrentBvid() : "null")
                            + " file=" + (audio != null ? (audio.getName() + " (" + audio.length() + "B)") : "NULL")
                            + " exists=" + (audio != null && audio.exists()));
                    }
                    if (audio == null || !audio.exists()) {
                        System.out.println("[Folia-__audio] 404! playerBvid=" + (audioPlayer != null ? audioPlayer.getCurrentBvid() : "null")
                            + " file=" + (audio != null ? audio.getName() : "NULL")
                            + " exists=" + (audio != null && audio.exists()));
                        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                        ex.sendResponseHeaders(404, 0); ex.getResponseBody().close(); return;
                    }
                    byte[] adata = java.nio.file.Files.readAllBytes(audio.toPath());
                    String name = audio.getName().toLowerCase();
                    // 实际下载的是 .m4a(AAC)，必须回 audio/mp4；写死 audio/mpeg 会让 WebEngine 判为
                    // ERROR_MEDIA_INVALID(errCode=260) 无法解码。
                    String mime = name.endsWith(".m4a") || name.endsWith(".m4s") || name.endsWith(".mp4")
                            ? "audio/mp4" : "audio/mpeg";
                    ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
                    ex.getResponseHeaders().set("Access-Control-Allow-Headers", "*");
                    ex.getResponseHeaders().set("Content-Type", mime);
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    // <audio> 加载/拖动会发 HEAD 与 Range 请求，必须正确响应，否则媒体初始化失败。
                    if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                        ex.sendResponseHeaders(200, -1); ex.getResponseBody().close(); return;
                    }
                    String range = ex.getRequestHeaders().getFirst("Range");
                    if (range != null && range.startsWith("bytes=")) {
                        try {
                            String spec = range.substring(6).trim();
                            int dash = spec.indexOf('-');
                            long start = Long.parseLong(spec.substring(0, dash));
                            long end = (dash + 1 < spec.length() && !spec.substring(dash + 1).isEmpty())
                                    ? Long.parseLong(spec.substring(dash + 1)) : adata.length - 1;
                            if (end >= adata.length) end = adata.length - 1;
                            if (start <= end) {
                                int len = (int) (end - start + 1);
                                ex.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + adata.length);
                                ex.sendResponseHeaders(206, len);
                                ex.getResponseBody().write(adata, (int) start, len);
                                ex.getResponseBody().close();
                                return;
                            }
                        } catch (Exception ignore) {}
                    }
                    ex.sendResponseHeaders(200, adata.length);
                    ex.getResponseBody().write(adata); ex.getResponseBody().close();
                    return;
                }
                if (path.equals("/")) path = "/index.html";
                File file = new File(rootDir, path.substring(1));
                if (!file.exists() || file.isDirectory()) {
                    // SPA fallback
                    file = new File(rootDir, "index.html");
                }
                if (!file.exists()) {
                    ex.sendResponseHeaders(404, 0);
                    ex.getResponseBody().close();
                    return;
                }
                byte[] data = java.nio.file.Files.readAllBytes(file.toPath());
                // Patch index.html: strip PWA service worker registration + unregister any existing SWs
                if (path.equals("/index.html")) {
                    String html = new String(data, StandardCharsets.UTF_8);
                    html = html.replaceAll("<link rel=\"manifest\"[^>]*>", "");
                    html = html.replaceAll("<script[^>]*registerSW[^>]*></script>", "");
                    html = html.replaceAll("<script id=\"vite-plugin-pwa:register-sw\"[^>]*></script>", "");
                    // Inline script: unregister existing SWs + delete caches — prevents stale SW from intercepting requests
                    String unregisterSw = "<script>"
                        + "if('serviceWorker' in navigator){navigator.serviceWorker.getRegistrations().forEach(function(r){r.unregister();});"
                        + "if(window.caches){caches.keys().then(function(keys){keys.forEach(function(k){caches.delete(k);});});}}"
                        + "document.addEventListener('DOMContentLoaded',function(){if('serviceWorker' in navigator){navigator.serviceWorker.getRegistrations().forEach(function(r){r.unregister();});}});}"
                        + "</script>";
                    html = html.replace("</head>", unregisterSw + "</head>");
                    data = html.getBytes(StandardCharsets.UTF_8);
                }
                String contentType = guessContentType(path);
                ex.getResponseHeaders().set("Content-Type", contentType + "; charset=utf-8");
                ex.sendResponseHeaders(200, data.length);
                ex.getResponseBody().write(data);
                ex.getResponseBody().close();
            } catch (Exception e) {
                try { ex.sendResponseHeaders(500, 0); ex.getResponseBody().close(); } catch (Exception ignored) {}
            }
        });
        foliaHttpServer.start();
        foliaHttpPort = ((java.net.InetSocketAddress) foliaHttpServer.getAddress()).getPort();
        System.out.println("[Folia] HttpServer started on port " + foliaHttpPort);
    }

    private void stopFoliaHttpServer() {
        if (foliaHttpServer != null) {
            foliaHttpServer.stop(0);
            foliaHttpServer = null;
            System.out.println("[Folia] HttpServer stopped");
        }
    }

    /** 浏览器存活监控：每秒检查，超过 8 秒没请求 → 浏览器已关 → 恢复音量/进度/3D 歌词 */
    private void startFoliaWatchdog() {
        stopFoliaWatchdog();
        foliaLastReqWallTime = System.currentTimeMillis();  // 初始化心跳
        foliaWatchdogRunning = true;
        foliaWatchdogThread = new Thread(() -> {
            System.out.println("[Folia] Watchdog started (timeout=8s)");
            while (foliaWatchdogRunning) {
                try {
                    Thread.sleep(1000);
                    if (!foliaWatchdogRunning) break;
                    if (!foliaOwningAudio) break;  // 已经恢复过了
                    long idleMs = System.currentTimeMillis() - foliaLastReqWallTime;
                    // 收到关闭上报（sendBeacon）后只需 2.5s 宽限；否则按 8s 判断
                    long timeoutMs = foliaCloseReportedAt > 0 ? 2500 : 8000;
                    if (idleMs > timeoutMs) {
                        System.out.println("[Folia] Watchdog: no request for " + idleMs + "ms → browser closed, restoring...");
                        restoreFromFolia();
                        stopFoliaHttpServer();
                        break;
                    }
                } catch (InterruptedException e) { break; }
            }
            foliaWatchdogRunning = false;
            System.out.println("[Folia] Watchdog stopped");
        }, "FoliaWatchdog");
        foliaWatchdogThread.setDaemon(true);
        foliaWatchdogThread.start();
    }

    private void stopFoliaWatchdog() {
        foliaWatchdogRunning = false;
        if (foliaWatchdogThread != null) {
            foliaWatchdogThread.interrupt();
            foliaWatchdogThread = null;
        }
    }

    private static String guessContentType(String path) {
        if (path.endsWith(".html")) return "text/html";
        if (path.endsWith(".js") || path.endsWith(".mjs")) return "application/javascript";
        if (path.endsWith(".css")) return "text/css";
        if (path.endsWith(".json")) return "application/json";
        if (path.endsWith(".svg")) return "image/svg+xml";
        if (path.endsWith(".png")) return "image/png";
        if (path.endsWith(".jpg") || path.endsWith(".jpeg")) return "image/jpeg";
        if (path.endsWith(".webp")) return "image/webp";
        if (path.endsWith(".ico")) return "image/x-icon";
        if (path.endsWith(".woff")) return "font/woff";
        if (path.endsWith(".woff2")) return "font/woff2";
        if (path.endsWith(".ttf")) return "font/ttf";
        if (path.endsWith(".otf")) return "font/otf";
        if (path.endsWith(".map")) return "application/json";
        return "application/octet-stream";
    }

    private String readResource(String path) {
        try (java.io.InputStream is = getClass().getResourceAsStream(path)) {
            if (is == null) return null;
            java.util.Scanner sc = new java.util.Scanner(is, "UTF-8").useDelimiter("\\A");
            String s = sc.hasNext() ? sc.next() : "";
            sc.close();
            return s;
        } catch (Exception e) { return null; }
    }

    /** 全量同步：歌词 + 进度 + 封面 + 元数据 */
    private void syncFoliaAll() {
        if (foliaEngine == null) return;
        try {
            String json = LyricRendererFX.getLyricsAsJson();
            foliaEngine.executeScript("if(window.__foliaAPI)window.__foliaAPI.setLyrics(" + json + ")");
            if (leftCoverImg != null && leftCoverImg.get() != null && leftCoverImg.get().getUrl() != null) {
                foliaEngine.executeScript("if(window.__foliaAPI)window.__foliaAPI.setCover(" + escapeJs(leftCoverImg.get().getUrl()) + ")");
            }
            String title = leftTitle != null ? leftTitle.getText() : "";
            String artist = leftArtist != null ? leftArtist.getText() : "";
            foliaEngine.executeScript("if(window.__foliaAPI)window.__foliaAPI.setMeta(" + escapeJs(title) + "," + escapeJs(artist) + ")");
        } catch (Exception ignored) {}
    }

    private void syncFoliaProgress(double seconds) {
        if (foliaEngine == null) return;
        try {
            foliaEngine.executeScript("if(window.__foliaAPI)window.__foliaAPI.setProgress(" + seconds + ")");
        } catch (Exception ignored) {}
    }

    private static String escapeJs(String s) {
        if (s == null) return "null";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\"";
    }

    /**
     * 从文件路径重新加载自定义字体并注册到 JVM（供重启后恢复拖入的字体）。
     * 返回实际注册到的 family 名；加载失败（文件缺失 / 格式不支持）返回 null。
     * 同时打印诊断信息，便于确认"重启后字体是否真的注册成功、family 名是否和存储的一致"。
     */
    private String reloadCustomFont(String tag, String path, String expectFamily) {
        if (path == null || path.isEmpty()) return null;
        java.io.File f = new java.io.File(path);
        if (!f.exists()) {
            System.out.println("[fonts] " + tag + " 自定义字体副本不存在: " + path);
            return null;
        }
        try {
            javafx.scene.text.Font ft = javafx.scene.text.Font.loadFont(f.toURI().toString(), 12);
            if (ft == null) {
                System.out.println("[fonts] " + tag + " 字体加载返回 null（可能格式不支持）: " + path);
                return null;
            }
            String realFam = ft.getFamily();
            boolean registered = java.util.Arrays.asList(javafx.scene.text.Font.getFamilies()).contains(realFam);
            System.out.println("[fonts] " + tag + " 自定义字体恢复: 期望=" + expectFamily
                    + " 实际=" + realFam + " 已注册=" + registered + " @ " + path);
            return realFam;
        } catch (Exception ex) {
            System.out.println("[fonts] " + tag + " 加载自定义字体失败: " + path + " " + ex);
            return null;
        }
    }

    /**
     * 把拖入的字体文件复制到应用数据目录（FONTS_DIR），返回副本路径。
     * 这样持久化的是字体文件本身，原文件被移动/删除后重启仍能用。
     * 复制失败则返回 null（调用方回退为用原文件）。
     */
    private static java.io.File copyFontToData(java.io.File src) {
        try {
            java.nio.file.Path dir = java.nio.file.Paths.get(FONTS_DIR);
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Path dst = dir.resolve(src.getName());
            java.nio.file.Files.copy(src.toPath(), dst,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            System.out.println("[fonts] 已保存字体副本: " + dst);
            return dst.toFile();
        } catch (Exception e) {
            System.out.println("[fonts] 保存字体副本失败: " + e.getMessage());
            return null;
        }
    }

    /** 判断文件是否为字体文件（支持 ttf/otf/ttc） */
    private static boolean isFontFile(java.io.File f) {
        if (f == null || !f.isFile()) return false;
        String n = f.getName().toLowerCase();
        return n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc");
    }

    /** 把当前配色方案写入 3D 渲染器（暗/亮背景高亮色 + 光晕色） */
    private void applyD3ColorScheme() {
        String[] colors = D3_COLOR_PRESETS.get(d3ColorScheme);
        if (colors == null) colors = D3_COLOR_PRESETS.get(D3_COLOR_DEFAULT);
        if (colors != null) LyricRendererFX.setColorScheme(colors[0], colors[1], colors[2]);
    }

    private void applyD3(LyricRendererFX.LyricConfig cfg) {
        applyD3ColorScheme();                    // 配色方案同步到渲染器（开窗前也生效）
        cfg.fontFamilyCN = lyricFontCN;          // 3D 歌词同样分中英文纹理
        cfg.fontFamily = lyricFontEN;
        cfg.rotateZ = d3RotateZ;
        cfg.autoFlipRotate = d3AutoFlipRotate;    // 位置靠右时自动反转倾角
        cfg.minScale = d3MinScale;
        cfg.strokeWidth = d3StrokeWidth;          // 文字描边宽度，复杂背景下更突出
        cfg.strokeAuto = d3StrokeAuto;           // 自动按背景明暗取反色描边；关闭时描边固定为比文字深一点
        cfg.blurEnabled = d3BlurEnabled;         // 上下高斯模糊开关
        cfg.maxScaleBoost = d3MaxScaleBoost;
        cfg.affectRows = d3AffectRows;
        cfg.transRange = d3TransRange;
        cfg.zoomPower = d3ZoomPower;
        cfg.scaleBig = d3ScaleBig;
        cfg.scaleSmall = d3ScaleSmall;
    }

    private String labelOfLyricSourceOrder(List<String> order) {
        for (Map.Entry<String, List<String>> e : LYRIC_SOURCE_ORDERS.entrySet()) {
            if (e.getValue().equals(order)) return e.getKey();
        }
        return LYRIC_SOURCE_LABELS[0];
    }

    private String labelOfLyricColor(Color c) {
        for (Map.Entry<String, Color> e : LYRIC_COLORS.entrySet()) {
            if (e.getValue().equals(c)) return e.getKey();
        }
        return "蓝色";
    }

    // ===== 账号管理 =====
    /** 打开 B 站登录窗口（头像与设置页共用同一入口） */
    private void openBiliLogin() {
        if (primaryStage == null) return;
        BiliLogin.openLogin(primaryStage, this::applyBiliCookie);
    }

    /** 登录成功回调：写盘 + 刷新头像与登录状态 */
    private void applyBiliCookie(String cookie) {
        biliCookie = cookie;
        BiliAudioFetcher.setCookie(cookie);
        BiliUidLyricService.setCookie(cookie);
        if (audioPlayer != null) audioPlayer.setCookie(cookie);
        saveCookie(cookie);
        loadAvatar(cookie);
        refreshAccountStatus();
        System.out.println("[login] 登录成功，cookie 已更新");
    }

    /** 退出登录：删除本地 Cookie 并把头像/状态复位 */
    private void logoutBili() {
        biliCookie = null;
        // 同步清掉歌词服务里的登录态，避免退出后它仍继续使用旧 cookie
        BiliUidLyricService.setCookie("");
        try { Files.deleteIfExists(Paths.get(COOKIE_FILE)); }
        catch (Exception e) { System.out.println("[logout] 删除 cookie 文件失败: " + e.getMessage()); }
        if (avatarImg != null) { avatarImg.setImage(null); avatarImg.setVisible(false); }
        if (avatarPlaceholder != null) {
            avatarPlaceholder.setText("U");
            avatarPlaceholder.setStyle("-fx-background-color:" + theme("avatarOffline") + ";-fx-background-radius:50%;"
                    + "-fx-text-fill:white;-fx-font-size:16px;-fx-font-weight:bold;");
            avatarPlaceholder.setVisible(true);
        }
        refreshAccountStatus();
        System.out.println("[logout] 已退出 B 站账号");
    }

    /** 刷新设置页「登录状态」标签 */
    private void refreshAccountStatus() {
        if (accountStatusLabel == null) return;
        boolean loggedIn = biliCookie != null && !biliCookie.isBlank();
        accountStatusLabel.setText(loggedIn ? "已登录" : "未登录");
        accountStatusLabel.setStyle("-fx-text-fill:" + (loggedIn ? theme("loginSuccess") : C_SUB)
                + ";-fx-font-size:13px;-fx-font-weight:" + (loggedIn ? "bold" : "normal") + ";");
    }

    /** 手动粘贴 Cookie：多行输入 + 后台校验，通过后写入并生效 */
    private void openManualCookieDialog() {
        if (primaryStage == null) return;
        javafx.scene.control.TextArea area = new javafx.scene.control.TextArea();
        area.setPromptText("SESSDATA=...; bili_jct=...; DedeUserID=...");
        area.setWrapText(true);
        area.setPrefRowCount(6);
        area.setPrefWidth(420);

        Label tip = new Label("在浏览器登录 B 站后，F12 → 网络 → 任意请求 → 请求头里的 Cookie 整段复制到下面");
        tip.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        tip.setWrapText(true);

        Button cancelBtn = new Button("取消");
        cancelBtn.setStyle("-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_TEXT
                + ";-fx-background-radius:6;-fx-padding:6 16;");
        attachButtonFx(cancelBtn);
        Button okBtn = new Button("保存");
        okBtn.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white"
                + ";-fx-background-radius:6;-fx-padding:6 16;");
        attachButtonFx(okBtn);

        HBox btns = new HBox(10, cancelBtn, okBtn);
        btns.setAlignment(Pos.CENTER_RIGHT);

        VBox box = new VBox(10, tip, area, btns);
        box.setStyle("-fx-background-color:" + C_PANEL + ";");
        box.setPadding(new Insets(16, 18, 16, 18));

        Stage dlg = new Stage();
        dlg.initOwner(primaryStage);
        dlg.initModality(Modality.WINDOW_MODAL);
        dlg.setTitle("设置 B 站 Cookie");
        dlg.setScene(new Scene(box));
        dlg.setOnShown(e -> hotkeyManager.setTextInputFocused(true));
        dlg.setOnHidden(e -> hotkeyManager.setTextInputFocused(false));
        cancelBtn.setOnAction(e -> dlg.close());
        okBtn.setOnAction(e -> {
            String c = area.getText() == null ? "" : area.getText().trim();
            if (c.isEmpty()) {
                Alert a = new Alert(Alert.AlertType.WARNING, "请先粘贴 Cookie", ButtonType.OK);
                a.initOwner(primaryStage); a.showAndWait();
                return;
            }
            okBtn.setDisable(true);
            okBtn.setText("验证中...");
            // 校验要打网络请求，放后台线程，别卡住界面
            new Thread(() -> {
                String face = fetchUserAvatar(c);
                Platform.runLater(() -> {
                    okBtn.setDisable(false);
                    okBtn.setText("验证并保存");
                    if (face == null) {
                        Alert a = new Alert(Alert.AlertType.ERROR,
                                "Cookie 无效或已过期，请重新复制", ButtonType.OK);
                        a.initOwner(primaryStage); a.showAndWait();
                        return;
                    }
                    applyBiliCookie(c);
                    dlg.close();
                    Alert a2 = new Alert(Alert.AlertType.INFORMATION,
                            "Cookie 已保存，登录成功", ButtonType.OK);
                    a2.initOwner(primaryStage); a2.showAndWait();
                });
            }).start();
        });

        dlg.sizeToScene();
        dlg.showAndWait();
    }

    private StackPane createAccountSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        accountStatusLabel = new Label();
        refreshAccountStatus();

        Button loginBtn = new Button("登录");
        loginBtn.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white"
                + ";-fx-background-radius:6;-fx-padding:6 16;");
        attachButtonFx(loginBtn);
        loginBtn.setOnAction(e -> openBiliLogin());

        Button cookieBtn = new Button("设置");
        cookieBtn.setStyle("-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:6 14;");
        attachButtonFx(cookieBtn);
        cookieBtn.setOnAction(e -> openManualCookieDialog());

        Button logoutBtn = new Button("退出");
        logoutBtn.setStyle("-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_SUB
                + ";-fx-background-radius:6;-fx-padding:6 14;");
        attachButtonFx(logoutBtn);
        logoutBtn.setOnAction(e -> {
            if (biliCookie == null || biliCookie.isBlank()) {
                Alert a = new Alert(Alert.AlertType.INFORMATION, "当前未登录", ButtonType.OK);
                a.initOwner(primaryStage); a.showAndWait();
                return;
            }
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    "确定要退出 B 站账号吗？", ButtonType.OK, ButtonType.CANCEL);
            confirm.initOwner(primaryStage);
            confirm.showAndWait()
                    .filter(r -> r == ButtonType.OK)
                    .ifPresent(r -> logoutBili());
        });

        content.getChildren().addAll(
                createSettingsCard("B 站账号",
                        createSettingRow("登录状态", "", accountStatusLabel),
                        createSettingRow("扫码登录", "", loginBtn),
                        createSettingRow("手动 Cookie", "", cookieBtn),
                        createSettingRow("退出登录", "", logoutBtn)
                )
        );
        content.getChildren().add(0, buildResetBar("账号管理", null));
        return wrapSettingsScroll(content);
    }

    // ===== 外观设置 =====
    /**
     * 应用顶栏磨砂玻璃。
     * 做法与歌词悬浮窗一致：不靠截图，而是让顶栏后面**真的没有不透明物**——
     * root 背景已改为透明，舞台本身是 TRANSPARENT，所以桌面能实时透进来。
     * 这里只给顶栏铺一层半透明蓝（原有配色，只调不透明度）+ 磨砂颗粒。
     */
    private void applyTitleBarFrost() {
        if (titleBar == null) return;
        double top = Math.max(0.0, Math.min(1.0, titleBarOpacity / 100.0));
        double bottom = top * 0.82;             // 保持原来的上深下浅比例
        titleBar.setBackground(new Background(
                java.util.List.of(new BackgroundFill(
                        new LinearGradient(0, 0, 0, 1, true, CycleMethod.NO_CYCLE,
                                new Stop(0.0, Color.web(themeOr("navBarTop", "primaryLight"), top)),
                                new Stop(1.0, Color.web(themeOr("navBarBottom", "primary"), bottom))),
                        CornerRadii.EMPTY, Insets.EMPTY)),
                java.util.List.of(new BackgroundImage(frostNoise(frostGrain),
                        BackgroundRepeat.REPEAT, BackgroundRepeat.REPEAT,
                        BackgroundPosition.CENTER, BackgroundSize.DEFAULT))));
        applyBgBlueFrost();   // 同一「磨砂强度」同时作用于浅蓝背景
    }

    /** 应用窗口不透明度（拖动时实时预览） */
    private void applyWindowOpacity(int v) {
        if (primaryStage != null) primaryStage.setOpacity(v / 100.0);
    }

    /** 应用窗口圆角：背景色保持透明（桌面要能透进来），只改圆角与裁剪矩形 */
    private void applyWindowCornerRadius(int v) {
        if (root != null) refreshRootGlass();
        if (rootClip != null) { rootClip.setArcWidth(v * 2); rootClip.setArcHeight(v * 2); }
    }

    /** 应用播放页封面圆角：图片裁剪 + 外框描边一起改 */
    private void applyCoverCornerRadius(int v) {
        if (leftCoverClip != null) { leftCoverClip.setArcWidth(v * 2); leftCoverClip.setArcHeight(v * 2); }
        if (leftCoverFrame != null) {
            leftCoverFrame.setStyle(
                    "-fx-background-color:" + theme("coverBg") + ";"
                            + "-fx-border-color:" + theme("coverBorder") + ";"
                            + "-fx-border-width:1.5;"
                            + "-fx-border-radius:" + v + "px;"
                            + "-fx-background-radius:" + v + "px;");
        }
    }

    /** 主题选择卡片：整块向下铺开所有主题，每行一个色块预览 + 名称 + 单选圆环按钮 */
    private Node buildThemePickerCard() {
        VBox rows = new VBox(2);
        final javafx.scene.Node[][] radios = new javafx.scene.Node[ALL_THEMES.size()][1];
        int i = 0;
        for (String name : ALL_THEMES.keySet()) {
            final String themeName = name;
            final int idx = i;
            Map<String, String> colors = ALL_THEMES.get(name);

            // 色块预览：主色 + 次色 + 背景三小圆
            HBox swatches = new HBox(4);
            swatches.setAlignment(Pos.CENTER_LEFT);
            for (String k : new String[]{"primary", "primaryLight", "rightBg"}) {
                Circle sw = new Circle(6);
                sw.setFill(themeColorOf(colors, k));
                sw.setStroke(Color.web("#00000022"));
                swatches.getChildren().add(sw);
            }

            Label nameLabel = new Label(name);
            nameLabel.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;");
            HBox.setHgrow(nameLabel, Priority.ALWAYS);

            boolean selected = name.equals(currentThemeName);
            javafx.scene.Node radio = createCustomCheckBox(selected, null);
            // 改成单选：点击时只选中当前项，其余取消。用一个无副作用的包装拦截点击
            radio.setOnMouseClicked(e -> {
                if (name.equals(currentThemeName)) return;   // 已选中不重复切换
                applyTheme(themeName);
                // 刷新本卡片所有单选按钮状态
                for (int j = 0; j < radios.length; j++) {
                    if (radios[j][0] == null) continue;
                    boolean on = (j == idx);
                    setRadioVisual(radios[j][0], on);
                }
                // 重建设置面板以套用新主题色（当前卡片本身也要重绘）
                refreshAppearancePanel();
            });
            radios[idx][0] = radio;

            HBox row = new HBox(10);
            row.setAlignment(Pos.CENTER_LEFT);
            row.setPadding(new Insets(7, 0, 7, 0));
            row.getChildren().addAll(swatches, nameLabel, radio);
            rows.getChildren().add(row);
            i++;
        }
        return createSettingsCard("主题风格", rows);
    }

    /** 从指定主题色表取色（不依赖全局 THEME，供主题预览用） */
    private static Color themeColorOf(Map<String, String> colors, String key) {
        String v = colors.get(key);
        if (v == null) v = defaultThemeColors().get(key);
        return v == null ? Color.GRAY : Color.web(v);
    }

    /** 直接设置圆环选择按钮的视觉（不走 createCustomCheckBox 自带的双击切换逻辑） */
    private static void setRadioVisual(javafx.scene.Node radio, boolean on) {
        if (!(radio instanceof StackPane sp) || sp.getChildren().size() < 2) return;
        javafx.scene.shape.Circle outer = (javafx.scene.shape.Circle) sp.getChildren().get(0);
        javafx.scene.shape.Circle inner = (javafx.scene.shape.Circle) sp.getChildren().get(1);
        inner.setOpacity(on ? 1 : 0);
        inner.setScaleX(on ? 1 : 0.3);
        inner.setScaleY(on ? 1 : 0.3);
        outer.setStroke(on ? themeColor("primary") : themeColor("checkboxRing"));
    }

    /** 重建外观设置面板（切主题后让面板内所有 setStyle 颜色跟着换） */
    private void refreshAppearancePanel() {
        if (settingsContentArea == null) return;
        Node fresh = createAppearanceSettingsPanel();
        settingsContentArea.getChildren().setAll(fresh);
        playSettingsPanelIn(fresh, 0);
    }

    private StackPane createAppearanceSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        // 三个滑块都接上：onChange 拖动实时生效，onRelease 松手写回字段并落盘
        // 顶栏磨砂：拖动时实时更新顶栏磨砂颗粒 + 浅蓝背景模糊（强度 0~30）
        final Slider[] barOpacityRef = new Slider[1];
        Node opacityBar = styleSettingsSlider(30, 100, titleBarOpacity,
                v -> { titleBarOpacity = v.intValue(); applyTitleBarFrost(); },
                () -> { titleBarOpacity = (int) barOpacityRef[0].getValue(); applyTitleBarFrost();
                        saveSettings();
                        System.out.println("[settings] 顶栏不透明度 → " + titleBarOpacity); });
        barOpacityRef[0] = getSliderFromStyledBox(opacityBar);

        final Slider[] grainRef = new Slider[1];
        Node grainBar = styleSettingsSlider(0, 30, frostGrain,
                v -> { frostGrain = v.intValue(); applyTitleBarFrost(); },
                () -> { frostGrain = (int) grainRef[0].getValue(); applyTitleBarFrost();
                        saveSettings();
                        System.out.println("[settings] 磨砂颗粒强度 → " + frostGrain); });
        grainRef[0] = getSliderFromStyledBox(grainBar);

        final Slider[] opacityRef = new Slider[1];
        Node opacityBox = styleSettingsSlider(50, 100, windowOpacity,
                v -> applyWindowOpacity(v.intValue()),
                () -> {
                    windowOpacity = (int) opacityRef[0].getValue();
                    applyWindowOpacity(windowOpacity);
                    saveSettings();
                    System.out.println("[settings] 窗口不透明度 → " + windowOpacity);
                });
        opacityRef[0] = getSliderFromStyledBox(opacityBox);

        final Slider[] radiusRef = new Slider[1];
        Node radiusBox = styleSettingsSlider(0, 20, windowCornerRadius,
                v -> applyWindowCornerRadius(v.intValue()),
                () -> {
                    windowCornerRadius = (int) radiusRef[0].getValue();
                    applyWindowCornerRadius(windowCornerRadius);
                    saveSettings();
                    System.out.println("[settings] 窗口圆角 → " + windowCornerRadius);
                });
        radiusRef[0] = getSliderFromStyledBox(radiusBox);

        final Slider[] coverRef = new Slider[1];
        Node coverBox = styleSettingsSlider(0, 30, coverCornerRadius,
                v -> applyCoverCornerRadius(v.intValue()),
                () -> {
                    coverCornerRadius = (int) coverRef[0].getValue();
                    applyCoverCornerRadius(coverCornerRadius);
                    saveSettings();
                    System.out.println("[settings] 封面圆角 → " + coverCornerRadius);
                });
        coverRef[0] = getSliderFromStyledBox(coverBox);

        // 浅蓝背景：与顶栏互不干扰的独立不透明度。拖动实时预览，松手写回字段并落盘
        final Slider[] blueRef = new Slider[1];
        Node blueBox = styleSettingsSlider(0, 100, bgBlueOpacity,
                v -> { bgBlueOpacity = v.intValue(); applyBgBlueOpacity(); updateCardBlur(); },
                () -> {
                    bgBlueOpacity = (int) blueRef[0].getValue();
                    applyBgBlueOpacity(); updateCardBlur();
                    saveSettings();
                    System.out.println("[settings] 浅蓝背景不透明度 → " + bgBlueOpacity);
                });
        blueRef[0] = getSliderFromStyledBox(blueBox);

        // 白色底：与浅蓝层叠加的独立不透明度。越低越透，桌面从白色底透出（与浅蓝层叠加）
        final Slider[] whiteRef = new Slider[1];
        Node whiteBox = styleSettingsSlider(0, 100, whiteBgOpacity,
                v -> { whiteBgOpacity = v.intValue(); applyWhiteBgOpacity(); updateCardBlur(); },
                () -> {
                    whiteBgOpacity = (int) whiteRef[0].getValue();
                    applyWhiteBgOpacity(); updateCardBlur();
                    saveSettings();
                    System.out.println("[settings] 白色背景不透明度 → " + whiteBgOpacity);
                });
        whiteRef[0] = getSliderFromStyledBox(whiteBox);

        // 浅蓝背景高斯模糊：独立于顶栏磨砂颗粒的调节项。拖动实时预览，松手写回字段并落盘
        final Slider[] blueBlurRef = new Slider[1];
        Node blueBlurBox = styleSettingsSlider(0, 30, bgBlueBlur,
                v -> { bgBlueBlur = v.intValue(); applyBgBlueFrost(); },
                () -> {
                    bgBlueBlur = (int) blueBlurRef[0].getValue();
                    applyBgBlueFrost();
                    saveSettings();
                    System.out.println("[settings] 浅蓝背景模糊 → " + bgBlueBlur);
                });
        blueBlurRef[0] = getSliderFromStyledBox(blueBlurBox);

        // 自定义背景图片（PCL 风格）：用户把图片放进 backgrounds 文件夹，这里直接下拉选择
        // 自定义背景图片（PCL 风格）：图片放进软件目录的 backgrounds 文件夹，启动时随机选一张
        String plainBtnStyle = "-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:6 14;";
        Label bgImgName = new Label();
        bgImgName.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        bgImgName.setMaxWidth(190);
        Runnable refreshBgName = () -> {
            if (backgroundImagePath != null && new File(backgroundImagePath).isFile()) {
                bgImgName.setText(new File(backgroundImagePath).getName());
            } else {
                File[] fs = backgroundImageFiles();
                bgImgName.setText(fs == null || fs.length == 0 ? "文件夹里还没有图片" : "启动时随机选一张");
            }
        };
        refreshBgName.run();
        Button bgFolderBtn = new Button("打开");
        bgFolderBtn.setStyle(plainBtnStyle);
        attachButtonFx(bgFolderBtn);
        bgFolderBtn.setOnAction(e -> {
            File dir = new File(BG_DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                showSimpleAlert("无法创建背景图片文件夹：" + BG_DIR);
                return;
            }
            openInExplorer(dir);
        });
        Button bgShuffleBtn = new Button("换一张");
        bgShuffleBtn.setStyle(plainBtnStyle);
        attachButtonFx(bgShuffleBtn);
        bgShuffleBtn.setOnAction(e -> {
            applyBackgroundFromDisk(true);
            refreshBgName.run();
        });
        HBox bgImgBox = new HBox(8, bgImgName, bgFolderBtn, bgShuffleBtn);
        bgImgBox.setAlignment(Pos.CENTER_RIGHT);

        final Slider[] bgImgOpacityRef = new Slider[1];
        Node bgImgOpacityBox = styleSettingsSlider(0, 100, bgImageOpacity,
                v -> {
                    bgImageOpacity = v.intValue();
                    if (bgImageLayer != null) bgImageLayer.setOpacity(bgImageOpacity / 100.0);
                },
                () -> {
                    bgImageOpacity = (int) bgImgOpacityRef[0].getValue();
                    applyCustomBackgroundImage();
                    saveSettings();
                    System.out.println("[settings] 背景图片不透明度 → " + bgImageOpacity);
                });
        bgImgOpacityRef[0] = getSliderFromStyledBox(bgImgOpacityBox);

        final Slider[] bgImgBlurRef = new Slider[1];
        Node bgImgBlurBox = styleSettingsSlider(0, 30, bgImageBlur,
                v -> {
                    bgImageBlur = v.intValue();
                    drawBackgroundImage();
                },
                () -> {
                    bgImageBlur = (int) bgImgBlurRef[0].getValue();
                    drawBackgroundImage();
                    saveSettings();
                });
        bgImgBlurRef[0] = getSliderFromStyledBox(bgImgBlurBox);

        content.getChildren().addAll(
                buildThemePickerCard(),
                createSettingsCard("顶栏（磨砂玻璃）",
                        createSettingRow("顶栏不透明度", "", opacityBar),
                        createSettingRow("磨砂强度", "", grainBar)
                ),
                createSettingsCard("背景",
                        createSettingRow("背景图片", "", bgImgBox),
                        createSettingRow("背景图片不透明度", "", bgImgOpacityBox),
                        createSettingRow("背景图片模糊", "", bgImgBlurBox),
                        createSettingRow("浅蓝背景不透明度", "", blueBox),
                        createSettingRow("浅蓝背景模糊", "", blueBlurBox),
                        createSettingRow("播放页毛玻璃卡片", "",
                                createCustomCheckBox(cardBlurEnabled, v -> {
                                    cardBlurEnabled = v;
                                    saveSettings();
                                    updateCardBlur();
                                })),
                        createSettingRow("白色背景不透明度", "", whiteBox)
                ),
                createSettingsCard("窗口",
                        createSettingRow("窗口不透明度", "", opacityBox),
                        createSettingRow("圆角半径", "", radiusBox)
                ),
                createSettingsCard("封面",
                        createSettingRow("封面圆角", "", coverBox)
                )
        );
        content.getChildren().add(0, buildResetBar("外观设置", this::resetAppearanceSettings));
        return wrapSettingsScroll(content);
    }

    // ===== 关于 =====
    private StackPane createAboutSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));
        content.getChildren().addAll(
                createSettingsCard("关于",
                        createSettingRow("程序名称", "", valueLabel("Plain BMusic Player")),
                        createSettingRow("版本", "", valueLabel("1.0-SNAPSHOT")),
                        createSettingRow("技术栈", "", valueLabel("JavaFX 21 + Maven")),
                        createSettingRow("B站API", "", valueLabel("WBI 签名 + 收藏夹")),
                        createSettingRow("歌词来源", "", valueLabel("QQ音乐 / 网易云 / 酷狗"))
                )
        );
        content.getChildren().add(0, buildResetBar("关于", null));
        return wrapSettingsScroll(content);
    }

    // ===== 设置页「整体重置」工具条与逐选项卡重置 =====
    /** 设置面板顶部「整体重置」工具条：点击后把当前选项卡的设置恢复默认并重建面板 */
    private HBox buildResetBar(String tabLabel, Runnable resetAction) {
        HBox bar = new HBox();
        bar.setAlignment(Pos.CENTER_RIGHT);
        bar.setPadding(new Insets(0, 0, 4, 0));
        bar.setSpacing(10);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label hint = new Label("恢复「" + tabLabel + "」全部设置为默认值");
        hint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        Button reset = new Button("重置");
        reset.setStyle("-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:5 16;-fx-cursor:hand;-fx-font-size:12px;");
        attachButtonFx(reset);
        if (resetAction == null) {
            reset.setDisable(true);
            reset.setTooltip(new Tooltip("该页面没有可重置的设置"));
        } else {
            reset.setOnAction(e -> {
                resetAction.run();
                saveSettings();
                switchSettingsTab(currentSettingsTab);   // 重建面板以反映默认值
                System.out.println("[settings] 「" + tabLabel + "」→ 整体重置");
            });
        }
        bar.getChildren().addAll(spacer, hint, reset);
        return bar;
    }

    /** 播放设置：恢复默认（自动播放关 / 列表循环 / 音量 50 / 高音质） */
    private void resetPlaybackSettings() {
        autoPlayOnStartup = false;
        loopMode = "列表循环";
        defaultVolume = 50;
        highAudioQuality = true;
        if (audioPlayer != null) {
            audioPlayer.setVolume(defaultVolume / 100.0);
            audioPlayer.setHighQuality(highAudioQuality);
        }
    }

    /** 歌词设置：恢复全部歌词与 3D 参数为默认并即时生效 */
    private void resetLyricsSettings() {
        playPageDisplay = "播放列表";
        lyricSourceOrder = BiliUidLyricService.DEFAULT_SOURCE_ORDER;
        lyricFontSize = 16;
        lyricFontCN = "Microsoft YaHei";
        lyricFontEN = "Computer Modern Italic";
        lyricFontCNPath = "";
        lyricFontENPath = "";
        lyricBold = true;
        lyricHighlight = LYRIC_COLORS.get("蓝色");
        useLyricRendererFX = false;
        lyricAnchor = "左";
        d3ColorScheme = D3_COLOR_DEFAULT;
        applyD3ColorScheme();
        d3AnchorX = LyricRendererFX.ANCHOR_LEFT;
        d3AutoFlipRotate = true;
        d3RotateZ = 30; d3MinScale = 0.7; d3MaxScaleBoost = 2.0; d3AffectRows = 8.0;
        d3TransRange = 1.1; d3ZoomPower = 3.0; d3ScaleBig = 1.55; d3ScaleSmall = 0.75;
        d3StrokeWidth = 0.7; d3StrokeAuto = false; d3BlurEnabled = true;
        if (lyricView != null) {
            lyricView.setFontSize(lyricFontSize);
            lyricView.setBold(lyricBold);
            lyricView.setFontFamilies(lyricFontCN, lyricFontEN);
        }
        applyD3();
        applyLyricAnchor();
        syncLyricRenderer();                 // 关闭 3D 悬浮窗（默认关）
        refreshLyricWithCurrentSettings();    // 用默认来源顺序重新取词
        applyPlayPageDisplay();
    }

    /** 外观设置：恢复默认并实时应用（窗口/封面圆角、不透明度、磨砂、背景等） */
    private void resetAppearanceSettings() {
        windowOpacity = 100;
        windowCornerRadius = (int) RADIUS;
        coverCornerRadius = (int) COVER_RADIUS;
        titleBarOpacity = 85;
        frostGrain = 14;
        bgBlueOpacity = 100;
        bgBlueBlur = 14;
        whiteBgOpacity = 100;
        cardBlurEnabled = true;
        backgroundImagePath = null;
        bgImageOpacity = 100;
        bgImageBlur = 0;
        bgSourceImage = null;
        if (!"默认浅蓝".equals(currentThemeName)) applyTheme("默认浅蓝");
        applyWindowOpacity(windowOpacity);
        applyWindowCornerRadius(windowCornerRadius);
        applyCoverCornerRadius(coverCornerRadius);
        applyTitleBarFrost();
        applyBgBlueOpacity();
        applyWhiteBgOpacity();
        applyBgBlueFrost();
        updateCardBlur();
        applyCustomBackgroundImage();
        refreshRootGlass();
    }

    /** 快捷键：清空全部全局快捷键绑定 */
    private void resetShortcutSettings() {
        hotkeyManager.setBinding(HotkeyManager.PLAY_PAUSE, "");
        hotkeyManager.setBinding(HotkeyManager.NEXT, "");
        hotkeyManager.setBinding(HotkeyManager.PREV, "");
        hotkeyManager.setBinding(HotkeyManager.DESKTOP_LYRIC, "");
    }

    // ===== 快捷键设置 =====
    /** 初始化全局快捷键：注册动作处理、Windows 下安装全局钩子，退出时卸载 */
    private void initHotkeys() {
        hotkeyManager.setActionHandler(action -> {
            switch (action) {
                case HotkeyManager.PLAY_PAUSE -> togglePlay();
                case HotkeyManager.NEXT -> nextSong();
                case HotkeyManager.PREV -> prevSong();
                case HotkeyManager.DESKTOP_LYRIC -> toggleDesktopLyric();
            }
        });
        if (isWindows()) {
            hotkeyManager.install();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> hotkeyManager.uninstall()));
        }
        // 文本输入框聚焦时不触发/拦截全局快捷键，避免影响正常输入
        Platform.runLater(() -> {
            if (primaryStage != null && primaryStage.getScene() != null) {
                primaryStage.getScene().focusOwnerProperty().addListener((o, oldV, newV) -> {
                    boolean typing = newV instanceof javafx.scene.control.TextInputControl;
                    hotkeyManager.setTextInputFocused(typing);
                });
            }
        });
    }

    /** 切换 3D 桌面歌词悬浮窗开关（供快捷键调用，与设置页开关逻辑一致） */
    private void toggleDesktopLyric() {
        useLyricRendererFX = !useLyricRendererFX;
        saveSettings();
        syncLyricRenderer();
    }

    private StackPane createShortcutSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        LinkedHashMap<String, String> actions = new LinkedHashMap<>();
        actions.put(HotkeyManager.PLAY_PAUSE, "播放 / 暂停");
        actions.put(HotkeyManager.NEXT, "下一首");
        actions.put(HotkeyManager.PREV, "上一首");
        actions.put(HotkeyManager.DESKTOP_LYRIC, "桌面歌词 开/关");

        List<Node> rows = new ArrayList<>();
        for (Map.Entry<String, String> e : actions.entrySet()) {
            String action = e.getKey();
            Button bindBtn = new Button();
            final String baseStyle = "-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                    + ";-fx-background-radius:6;-fx-padding:6 14;-fx-min-width:150px;";
            final String recStyle = "-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white"
                    + ";-fx-background-radius:6;-fx-padding:6 14;-fx-min-width:150px;";
            bindBtn.setStyle(baseStyle);
            Runnable refresh = () -> {
                String b = hotkeyManager.getBinding(action);
                bindBtn.setText(b.isEmpty() ? "未设置" : b);
                boolean rec = hotkeyManager.isRecording() && action.equals(hotkeyManager.getRecordingAction());
                bindBtn.setStyle(rec ? recStyle : baseStyle);
            };
            refresh.run();
            bindBtn.setOnAction(ev -> {
                if (hotkeyManager.isRecording()) {
                    hotkeyManager.cancelRecording();
                    refresh.run();
                    return;
                }
                bindBtn.setText("请按下按键…(Esc 清空)");
                bindBtn.setStyle(recStyle);
                bindBtn.setDisable(true);   // 录制期间禁用，避免空格/回车再次触发该按钮取消录制
                hotkeyManager.startRecording(action, combo -> {
                    // 录到组合键则绑定；按 Esc(combo==null) 则清空该动作绑定
                    hotkeyManager.setBinding(action, combo == null ? "" : combo);
                    saveSettings();
                    Platform.runLater(() -> {
                        bindBtn.setDisable(false);
                        refresh.run();
                    });
                });
            });
            rows.add(createSettingRow(e.getValue(), "点击按钮后按下要绑定的按键组合（全局生效）", bindBtn));
        }

        content.getChildren().addAll(
                createSettingsCard("全局快捷键", rows.toArray(new Node[0])),
                createSettingsCard("说明",
                        createSettingRow("生效范围", "", valueLabel("未聚焦也生效（仅 Windows）")),
                        createSettingRow("取消绑定", "", valueLabel("按 Esc 取消录制"))
                )
        );
        content.getChildren().add(0, buildResetBar("快捷键", this::resetShortcutSettings));
        return wrapSettingsScroll(content);
    }

    // ===== 辅助：PCL 风格设置卡片 =====
    private VBox createSettingsCard(String title, Node... rows) {
        Label header = new Label(title);
        header.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:14px;-fx-font-weight:bold;");
        header.setPadding(new Insets(0, 0, 10, 0));

        VBox content = new VBox(0);
        content.getChildren().addAll(rows);

        VBox card = new VBox(0, header, content);
        card.setStyle(
                "-fx-background-color:-card-bg;"
                + "-fx-background-radius:10;"
                + "-fx-border-color:" + theme("cardBorder") + ";"
                + "-fx-border-width:1;"
                + "-fx-border-radius:10;"
                + "-fx-padding:16 20;"
        );

        DropShadow ds = new DropShadow();
        ds.setRadius(8);
        ds.setSpread(0);
        ds.setColor(Color.web(C_PRIMARY, 0.06));
        ds.setOffsetY(2);
        card.setEffect(ds);

        card.setOnMouseEntered(e -> {
            // 悬停：阴影先铺开、卡片再轻轻浮起（两条动画错开收尾，浮起更"软"）
            if (card.getProperties().get("cardHoverTL") instanceof Timeline prev) prev.stop();
            Timeline t = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(ds.colorProperty(), ds.getColor()),
                            new KeyValue(ds.radiusProperty(), ds.getRadius()),
                            new KeyValue(card.translateYProperty(), card.getTranslateY())),
                    new KeyFrame(Duration.millis(260),
                            new KeyValue(ds.colorProperty(), Color.web(C_PRIMARY, 0.25), Interpolator.EASE_OUT),
                            new KeyValue(ds.radiusProperty(), 16.0, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(320),
                            new KeyValue(card.translateYProperty(), -2.0, Interpolator.EASE_BOTH)));
            card.getProperties().put("cardHoverTL", t);
            t.play();
        });
        card.setOnMouseExited(e -> {
            if (card.getProperties().get("cardHoverTL") instanceof Timeline prev) prev.stop();
            Timeline t = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(ds.colorProperty(), ds.getColor()),
                            new KeyValue(ds.radiusProperty(), ds.getRadius()),
                            new KeyValue(card.translateYProperty(), card.getTranslateY())),
                    new KeyFrame(Duration.millis(280),
                            new KeyValue(ds.colorProperty(), Color.rgb(0, 0, 0, 0.04), Interpolator.EASE_OUT),
                            new KeyValue(ds.radiusProperty(), 8.0, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(340),
                            new KeyValue(card.translateYProperty(), 0.0, Interpolator.EASE_BOTH)));
            card.getProperties().put("cardHoverTL", t);
            t.play();
        });

        return card;
    }

    // ===== 辅助：自定义圆环 CheckBox（选中=蓝环+蓝心，未选中=灰环）=====
    private Node createCustomCheckBox(boolean selected) {
        return createCustomCheckBox(selected, null);
    }

    // onChange：值变化时回调（子线程安全，JavaFX 事件线程调用）
    private Node createCustomCheckBox(boolean selected, Consumer<Boolean> onChange) {
        Circle outerRing = new Circle(7);
        outerRing.setFill(Color.WHITE);
        outerRing.setStroke(themeColor("checkboxRing"));
        outerRing.setStrokeWidth(1.5);

        Circle innerDot = new Circle(4);
        innerDot.setFill(Color.web(C_PRIMARY));
        innerDot.setOpacity(selected ? 1 : 0);
        innerDot.setScaleX(selected ? 1 : 0.3);
        innerDot.setScaleY(selected ? 1 : 0.3);

        StackPane check = new StackPane(outerRing, innerDot);
        check.setPrefSize(18, 18);
        check.setCursor(Cursor.HAND);

        boolean[] state = {selected};
        Runnable toggle = () -> {
            state[0] = !state[0];
            Color targetRing = state[0] ? themeColor("primary") : themeColor("checkboxRing");
            Timeline t = new Timeline(
                    new KeyFrame(Duration.ZERO,
                            new KeyValue(innerDot.opacityProperty(), innerDot.getOpacity()),
                            new KeyValue(innerDot.scaleXProperty(), innerDot.getScaleX()),
                            new KeyValue(innerDot.scaleYProperty(), innerDot.getScaleY()),
                            new KeyValue(outerRing.strokeProperty(), outerRing.getStroke())),
                    new KeyFrame(Duration.millis(150),
                            new KeyValue(innerDot.opacityProperty(), state[0] ? 1.0 : 0.0, Interpolator.EASE_OUT),
                            new KeyValue(innerDot.scaleXProperty(), state[0] ? 1.0 : 0.3, Interpolator.EASE_OUT),
                            new KeyValue(innerDot.scaleYProperty(), state[0] ? 1.0 : 0.3, Interpolator.EASE_OUT),
                            new KeyValue(outerRing.strokeProperty(), targetRing, Interpolator.EASE_OUT)));
            t.play();
            if (onChange != null) onChange.accept(state[0]);
        };
        check.setOnMouseClicked(e -> {
            toggle.run();
            e.consume();   // 阻止冒泡：外层整行点击不会再切换一次
        });
        // 供外层整行点击/读取状态使用
        check.getProperties().put("toggle", toggle);
        check.getProperties().put("checkedState", state);

        return check;
    }

    // ===== 辅助：设置行（左侧标签+描述，右侧控件）=====
    private HBox createSettingRow(String label, String desc, Node control) {
        HBox row = new HBox();
        row.setAlignment(Pos.CENTER_LEFT);
        row.setPadding(new Insets(11, 0, 11, 0));
        row.setStyle("-fx-border-color:transparent transparent " + theme("divider") + " transparent;-fx-border-width:0 0 1 0;");

        VBox labelBox = new VBox(2);
        HBox.setHgrow(labelBox, Priority.ALWAYS);
        Label titleLabel = new Label(label);
        titleLabel.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;");
        labelBox.getChildren().add(titleLabel);
        // 描述留空时不渲染副标题，行高更紧凑
        if (desc != null && !desc.isBlank()) {
            Label descLabel = new Label(desc);
            descLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
            labelBox.getChildren().add(descLabel);
        }

        HBox controlBox = new HBox(control);
        controlBox.setAlignment(Pos.CENTER_RIGHT);
        row.getChildren().addAll(labelBox, controlBox);
        return row;
    }

    /** 设置行右侧的纯文本值（不参与交互） */
    private Label valueLabel(String text) {
        Label l = new Label(text);
        l.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
        return l;
    }

    // ===== 辅助：ComboBox 快捷创建 =====
    private ComboBox<String> createComboBox(String... items) {
        ComboBox<String> cb = new ComboBox<>();
        cb.getItems().addAll(items);
        cb.setValue(items[0]);
        cb.setStyle("-fx-background-radius:6;-fx-pref-width:160;");
        cb.getStyleClass().add("pcl-combo");
        bindPopupFade(cb);
        bindComboHoverScale(cb);
        return cb;
    }

    // ===== 辅助：设置页 Slider 统一样式（仿播放页进度条 + 百分比提示）=====
    /** 从 styleSettingsSlider 返回的包装 HBox 中取出真正的 Slider 引用 */
    private Slider getSliderFromStyledBox(Node box) {
        if (box instanceof HBox hb && !hb.getChildren().isEmpty()) {
            Node last = hb.getChildren().get(hb.getChildren().size() - 1);
            if (last instanceof Slider s) return s;
        }
        throw new IllegalArgumentException("styleSettingsSlider 返回的容器结构已变");
    }

    private Node styleSettingsSlider(double min, double max, double value) {
        return styleSettingsSlider(min, max, value, null, null);
    }

    private Node styleSettingsSlider(double min, double max, double value, Consumer<Double> onChange) {
        return styleSettingsSlider(min, max, value, onChange, null);
    }

    // onChange：拖动时实时回调（值为当前滑块数值）；onRelease：松手时回调（用于落盘）
    private Node styleSettingsSlider(double min, double max, double value, Consumer<Double> onChange, Runnable onRelease) {
        Slider s = new Slider(min, max, value);
        s.getStyleClass().add("progress-slider");
        s.setCursor(Cursor.HAND);
        s.setPrefWidth(140);
        s.setShowTickLabels(false);
        s.setShowTickMarks(false);
        setupSliderTrackFill(s);

        Label pctLabel = new Label();
        pctLabel.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;-fx-font-weight:bold;");
        pctLabel.setPrefWidth(34);
        pctLabel.setAlignment(Pos.CENTER);
        pctLabel.setOpacity(0);
        pctLabel.setMouseTransparent(true);
        pctLabel.setText((int) value + "%");

        s.setOnMousePressed(e -> {
            Timeline in = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(pctLabel.opacityProperty(), pctLabel.getOpacity())),
                    new KeyFrame(Duration.millis(120), new KeyValue(pctLabel.opacityProperty(), 1.0, Interpolator.EASE_OUT)));
            in.play();
        });
        s.setOnMouseReleased(e -> {
            Timeline out = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(pctLabel.opacityProperty(), pctLabel.getOpacity())),
                    new KeyFrame(Duration.millis(200), new KeyValue(pctLabel.opacityProperty(), 0.0, Interpolator.EASE_OUT)));
            out.play();
            if (onRelease != null) onRelease.run();
        });
        s.valueProperty().addListener((obs, o, n) -> {
            int pct;
            if (min == 0 && max == 100) pct = (int) (s.getValue() + 0.5);
            else pct = (int) Math.round(s.getValue());
            pctLabel.setText(pct + "%");
            if (onChange != null) onChange.accept(s.getValue());
        });

        HBox box = new HBox(6, pctLabel, s);
        box.setAlignment(Pos.CENTER_RIGHT);
        return box;
    }

    // 数值格式化：整数不显小数，否则两位（避免某些区域用逗号作小数点）
    private static String fmtDouble(double v) {
        if (Math.abs(v - Math.round(v)) < 1e-6) return String.valueOf((int) Math.round(v));
        return String.format("%.2f", v);
    }

    // 通用数值滑块：实时显示真实数值（非百分比），用于 3D 歌词参数等连续量
    private Node rangedSlider(double min, double max, double value, double step,
                              java.util.function.Function<Double, String> fmt,
                              java.util.function.Consumer<Double> onChange, Runnable onRelease) {
        Slider s = new Slider(min, max, value);
        s.getStyleClass().add("progress-slider");
        s.setCursor(Cursor.HAND);
        s.setPrefWidth(140);
        s.setShowTickLabels(false);
        s.setShowTickMarks(false);
        s.setBlockIncrement(step);
        setupSliderTrackFill(s);
        Label valLabel = new Label(fmt.apply(value));
        valLabel.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;-fx-font-weight:bold;");
        valLabel.setPrefWidth(46);
        valLabel.setAlignment(Pos.CENTER);
        s.valueProperty().addListener((obs, o, n) -> {
            valLabel.setText(fmt.apply(s.getValue()));
            if (onChange != null) onChange.accept(s.getValue());
        });
        s.setOnMouseReleased(e -> { if (onRelease != null) onRelease.run(); });
        HBox box = new HBox(6, valLabel, s);
        box.setAlignment(Pos.CENTER_RIGHT);
        return box;
    }

    /** 从 rangedSlider 返回的包装 HBox 中取出数值 Label（用于改成"自动"等自定义文案） */
    private Label getLabelFromRangedBox(Node box) {
        if (box instanceof HBox hb && !hb.getChildren().isEmpty()) {
            Node first = hb.getChildren().get(0);
            if (first instanceof Label lb) return lb;
        }
        return null;
    }

    // ==================== 工具箱：选择并下载音乐 ====================

    /** 下载目录（未选择时默认 用户目录/Music/PlainBMusicPlayer，真正开始下载时才创建目录） */
    private File currentDownloadDir() {
        if (downloadDir == null) {
            downloadDir = new File(System.getProperty("user.home"), "Music/PlainBMusicPlayer");
        }
        return downloadDir;
    }

    /** 去掉 Windows 文件名非法字符，避免下载因路径非法失败 */
    private static String sanitizeFileName(String name) {
        if (name == null || name.isBlank()) return "未命名";
        String s = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (s.length() > 80) s = s.substring(0, 80).trim();
        return s.isEmpty() ? "未命名" : s;
    }

    /** 用系统资源管理器打开目录（失败只打日志，不影响功能） */
    private static void openInExplorer(File dir) {
        try {
            if (dir == null) return;
            if (!dir.exists()) dir.mkdirs();
            java.awt.Desktop.getDesktop().open(dir);
        } catch (Exception e) {
            System.err.println("[toolbox] 打开目录失败: " + e.getMessage());
        }
    }

    /** 收集文件夹里的音频文件（只看当前层，按文件名排序），供人声分离批量处理 */
    private static List<File> listAudioFiles(File dir) {        List<File> out = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) return out;
        File[] fs = dir.listFiles();
        if (fs == null) return out;
        for (File f : fs) {
            if (!f.isFile()) continue;
            String n = f.getName().toLowerCase();
            if (n.endsWith(".mp3") || n.endsWith(".wav") || n.endsWith(".flac") || n.endsWith(".m4a")
                    || n.endsWith(".aac") || n.endsWith(".ogg")) out.add(f);
        }
        out.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        return out;
    }

    // ==================== 剪辑：多片段时间轴 + 波形绘制 + PCM 编辑 ====================

    /** 时间轴上的一个音频片段；pcm 为 44.1k 立体声 float[2][帧] */
    private static final class ClipSeg {
        final String name;
        float[][] pcm;

        ClipSeg(String name, float[][] pcm) {
            this.name = name;
            this.pcm = pcm;
        }

        int frames() {
            return pcm == null || pcm.length == 0 ? 0 : pcm[0].length;
        }
    }

    // 剪辑器状态放实例字段：设置页切走再切回来，时间轴、选区、播放头都还在
    private final List<ClipSeg> clipSegments = new ArrayList<>();
    private List<ClipSeg> clipUndo = null;        // 单步撤销快照
    private float[][] clipClipboard = null;       // 剪贴板（选区副本）
    private float[][] clipEnv = null;             // 整条时间轴的峰值包络
    private final double[] clipSel = {0, 0};      // 选区（秒）
    private double clipPlayHead = -1;             // 播放头（秒），-1 不显示
    private double clipDragAnchor = -1;           // 拖拽选区锚点（秒），-1 表示没在拖
    private Canvas clipCanvas = null;             // 当前面板的画布（面板重建会换新的）
    private Label clipSelLabel = null;
    private Label clipInfoLabel = null;
    private Label clipStatusLabel = null;
    private Button clipPlayBtn = null;
    private ComboBox<String> clipSegCombo = null;
    private boolean clipComboSync = false;        // 程序化切换下拉项时跳过回调
    private String clipTempPath = null;           // 试听用的临时 wav，编辑后失效
    private boolean clipPreparing = false;        // 正在后台把时间轴落成临时 wav
    private javafx.scene.media.MediaPlayer clipPlayer = null;
    private File clipLastDir = null;              // 上次导入/导出的目录

    /** 时间轴总采样数 */
    private int clipFrames() {
        int n = 0;
        for (ClipSeg s : clipSegments) {
            if (s.frames() > 0) n += s.frames();
        }
        return n;
    }

    private double clipDuration() {
        return clipFrames() / (double) VocalSeparationService.SAMPLE_RATE;
    }

    /** 把整条时间轴拼成一个双声道缓冲（包络 / 试听 / 导出都用它） */
    private float[][] clipCombine() {
        int n = clipFrames();
        if (n <= 0) return null;
        float[][] out = new float[2][n];
        int off = 0;
        for (ClipSeg s : clipSegments) {
            int len = s.frames();
            if (len <= 0) continue;
            System.arraycopy(s.pcm[0], 0, out[0], off, len);
            System.arraycopy(s.pcm[1], 0, out[1], off, len);
            off += len;
        }
        return out;
    }

    /** 撤销快照：片段对象是新建的，pcm 数组共享（只有静音会换新数组再改） */
    private List<ClipSeg> clipSnapshot() {
        List<ClipSeg> snap = new ArrayList<>(clipSegments.size());
        for (ClipSeg s : clipSegments) snap.add(new ClipSeg(s.name, s.pcm));
        return snap;
    }

    /** 每次编辑前调用：先停掉试听，再留一份快照给 Ctrl+Z */
    private void clipBeginEdit() {
        stopClipPlayback();
        clipUndo = clipSnapshot();
    }

    private void clipUndoLast() {
        if (clipUndo == null) {
            clipSetStatus("没有可撤销的编辑");
            return;
        }
        stopClipPlayback();
        clipSegments.clear();
        clipSegments.addAll(clipUndo);
        clipUndo = null;
        clipSel[0] = clipSel[1] = 0;
        clipRefresh();
        clipSetStatus("已撤销上一步编辑");
    }

    /** 删除时间轴 [from,to) 采样：跨片段都正确，整段被删干净的直接移除 */
    private void clipDeleteRange(int from, int to) {
        int total = clipFrames();
        int f = Math.max(0, Math.min(total, from));
        int t = Math.max(f, Math.min(total, to));
        if (t <= f) return;
        List<ClipSeg> out = new ArrayList<>(clipSegments.size());
        int off = 0;
        for (ClipSeg s : clipSegments) {
            int len = s.frames();
            int s0 = off;
            off += len;
            if (len <= 0) continue;
            if (off <= f || s0 >= t) {
                out.add(s);
                continue;
            }
            int a = Math.max(f, s0) - s0;          // 段内删除起点
            int b = Math.min(t, off) - s0;         // 段内删除终点
            int keep = len - (b - a);
            if (keep <= 0) continue;               // 整段都在选区里
            float[][] pcm = new float[2][keep];
            for (int c = 0; c < 2; c++) {
                System.arraycopy(s.pcm[c], 0, pcm[c], 0, a);
                System.arraycopy(s.pcm[c], b, pcm[c], a, len - b);
            }
            out.add(new ClipSeg(s.name, pcm));
        }
        clipSegments.clear();
        clipSegments.addAll(out);
    }

    /** 裁剪到 [from,to)：先删右边再删左边，先删右侧不会打乱左侧索引 */
    private void clipCropRange(int from, int to) {
        clipDeleteRange(to, clipFrames());
        clipDeleteRange(0, from);
    }

    /** 把 [from,to) 静音（跨片段） */
    private void clipMuteRange(int from, int to) {
        int f = Math.max(0, from);
        int t = Math.min(clipFrames(), to);
        if (t <= f) return;
        int off = 0;
        for (ClipSeg s : clipSegments) {
            int len = s.frames();
            int s0 = off;
            off += len;
            if (len <= 0 || off <= f || s0 >= t) continue;
            int a = Math.max(f, s0) - s0;
            int b = Math.min(t, off) - s0;
            // 撤销快照共享 pcm，静音必须换一份新数组再改
            s.pcm = new float[][]{s.pcm[0].clone(), s.pcm[1].clone()};
            java.util.Arrays.fill(s.pcm[0], a, b, 0f);
            java.util.Arrays.fill(s.pcm[1], a, b, 0f);
        }
    }

    /** 在 at 采样处插入一段音频（必要时把所在片段切成两段） */
    private void clipInsert(int at, String name, float[][] pcm) {
        if (pcm == null || pcm[0].length == 0) return;
        int pos = Math.max(0, Math.min(clipFrames(), at));
        List<ClipSeg> out = new ArrayList<>(clipSegments.size() + 2);
        int off = 0;
        boolean done = false;
        for (ClipSeg s : clipSegments) {
            int len = s.frames();
            int s0 = off;
            off += len;
            if (!done && pos < off) {
                int cut = pos - s0;
                if (cut > 0) out.add(new ClipSeg(s.name, clipCrop(s.pcm, 0, cut)));
                out.add(new ClipSeg(name, pcm));
                done = true;
                if (cut < len) out.add(new ClipSeg(s.name, clipCrop(s.pcm, cut, len)));
            } else {
                out.add(s);
            }
        }
        if (!done) out.add(new ClipSeg(name, pcm));
        clipSegments.clear();
        clipSegments.addAll(out);
    }

    /** 采样点落在哪个片段（越界返回 -1） */
    private int clipSegIndexAt(int frame) {
        int off = 0;
        for (int i = 0; i < clipSegments.size(); i++) {
            int len = clipSegments.get(i).frames();
            if (frame < off + len) return i;
            off += len;
        }
        return -1;
    }

    /** 片段 i 在时间轴上的起点（秒） */
    private double clipSegStart(int index) {
        int off = 0;
        for (int i = 0; i < index && i < clipSegments.size(); i++) off += clipSegments.get(i).frames();
        return off / (double) VocalSeparationService.SAMPLE_RATE;
    }

    private String clipSegLabel(int i) {
        ClipSeg s = clipSegments.get(i);
        String n = s.name;
        if (n.length() > 16) n = n.substring(0, 15) + "…";
        return (i + 1) + ". " + n + " · " + fmtClipTime(s.frames() / (double) VocalSeparationService.SAMPLE_RATE);
    }

    private int clipSelFrom() {
        return Math.max(0, Math.min(clipFrames(),
                (int) Math.round(Math.min(clipSel[0], clipSel[1]) * VocalSeparationService.SAMPLE_RATE)));
    }

    private int clipSelTo() {
        return Math.max(0, Math.min(clipFrames(),
                (int) Math.round(Math.max(clipSel[0], clipSel[1]) * VocalSeparationService.SAMPLE_RATE)));
    }

    /** 选区是否够长（≥100 采样，约 2ms），用来挡掉单击误操作 */
    private boolean clipHasSelection() {
        return clipSelTo() - clipSelFrom() >= 100;
    }

    /** 编辑后统一收尾：重算包络、同步下拉与文案、重绘 */
    private void clipRefresh() {
        clipEnv = clipEnvelope(clipCombine(), 2000);
        double dur = clipDuration();
        clipSel[0] = Math.max(0, Math.min(dur, clipSel[0]));
        clipSel[1] = Math.max(0, Math.min(dur, clipSel[1]));
        if (clipPlayHead > dur) clipPlayHead = dur;
        clipTempPath = null;      // 内容变了，上次试听的临时文件作废
        refreshClipCombo();
        updateClipLabels();
        clipDraw();
    }

    private void updateClipLabels() {
        double dur = clipDuration();
        if (clipInfoLabel != null) {
            clipInfoLabel.setText(clipSegments.isEmpty()
                    ? "未导入音频"
                    : clipSegments.size() + " 个片段 · 总长 " + fmtClipTime(dur));
        }
        if (clipSelLabel == null) return;
        if (dur <= 0) {
            clipSelLabel.setText("点右上角「导入音频」把歌排进时间轴（支持一次选多个）");
            return;
        }
        double a = Math.min(clipSel[0], clipSel[1]), b = Math.max(clipSel[0], clipSel[1]);
        if (b - a < 0.01) {
            clipSelLabel.setText("总长 " + fmtClipTime(dur)
                    + (clipPlayHead >= 0 ? " · 播放头 " + fmtClipTime(clipPlayHead) : " · 在波形上拖拽选择片段"));
            return;
        }
        clipSelLabel.setText("选区 " + fmtClipTime(a) + " → " + fmtClipTime(b)
                + "（" + String.format(java.util.Locale.ROOT, "%.2f", b - a) + " 秒）");
    }

    /** 重建片段下拉框（片段增删/顺序变化后调用） */
    private void refreshClipCombo() {
        ComboBox<String> cb = clipSegCombo;
        if (cb == null) return;
        clipComboSync = true;
        cb.getItems().clear();
        for (int i = 0; i < clipSegments.size(); i++) cb.getItems().add(clipSegLabel(i));
        clipComboSync = false;
        clipComboSelectCurrent();
    }

    /** 把播放头所在片段同步到下拉框（不触发选中回调） */
    private void clipComboSelectCurrent() {
        ComboBox<String> cb = clipSegCombo;
        if (cb == null || clipSegments.isEmpty()) return;
        int idx = clipPlayHead >= 0
                ? clipSegIndexAt((int) Math.round(clipPlayHead * VocalSeparationService.SAMPLE_RATE))
                : cb.getSelectionModel().getSelectedIndex();
        if (idx < 0 || idx >= clipSegments.size()) idx = clipSegments.size() - 1;
        if (idx == cb.getSelectionModel().getSelectedIndex()) return;
        clipComboSync = true;
        cb.getSelectionModel().select(idx);
        clipComboSync = false;
    }

    private void clipSetStatus(String text) {
        if (clipStatusLabel != null) clipStatusLabel.setText(text == null ? "" : text);
    }

    /** 停掉试听（面板重建、编辑、撤销时都要先停） */
    private void stopClipPlayback() {
        clipPreparing = false;
        javafx.scene.media.MediaPlayer mp = clipPlayer;
        clipPlayer = null;
        if (mp != null) {
            try {
                mp.stop();
                mp.dispose();
            } catch (Exception ignored) {
            }
        }
        if (clipPlayBtn != null) clipPlayBtn.setText("试听");
    }

    /** 试听：有选区就播选区，没有就从播放头播到结尾，再没有就从头播 */
    private void clipTogglePlay() {
        if (clipPlayer != null) {
            stopClipPlayback();
            clipSetStatus("已停止试听");
            return;
        }
        if (clipPreparing) {          // 正在准备临时文件时再按一次 = 取消
            clipPreparing = false;
            clipSetStatus("已取消试听");
            return;
        }
        float[][] buf = clipCombine();
        if (buf == null) {
            clipSetStatus("请先导入音频");
            return;
        }
        double dur = buf[0].length / (double) VocalSeparationService.SAMPLE_RATE;
        final double from, to;
        if (clipHasSelection()) {
            from = Math.min(clipSel[0], clipSel[1]);
            to = Math.min(dur, Math.max(clipSel[0], clipSel[1]));
        } else if (clipPlayHead >= 0 && clipPlayHead < dur) {
            from = clipPlayHead;
            to = dur;
        } else {
            from = 0;
            to = dur;
        }
        String path = clipTempPath;
        if (path != null && Files.isRegularFile(Paths.get(path))) {
            startClipPlayer(path, from, to);
            return;
        }
        // 时间轴可能很长：先把当前内容落成临时 wav（后台写，别卡界面）
        clipPreparing = true;
        clipSetStatus("正在准备试听…（再按一次空格可取消）");
        new Thread(() -> {
            try {
                File tmp = File.createTempFile("pcl-clip-", ".wav");
                tmp.deleteOnExit();
                WavUtil.write16(tmp, buf, VocalSeparationService.SAMPLE_RATE);
                final String p = tmp.getAbsolutePath();
                Platform.runLater(() -> {
                    if (!clipPreparing) return;
                    clipPreparing = false;
                    clipTempPath = p;
                    startClipPlayer(p, from, to);
                });
            } catch (Exception ex) {
                Platform.runLater(() -> {
                    clipPreparing = false;
                    clipSetStatus("试听失败：" + ex.getMessage());
                });
            }
        }, "clip-preview").start();
    }

    /** 用落成临时 wav 的当前时间轴起播（from..to 秒） */
    private void startClipPlayer(String path, double from, double to) {
        try {
            if (audioPlayer != null && audioPlayer.isPlaying()) audioPlayer.pause();   // 别和播放器抢声音
            final javafx.scene.media.MediaPlayer mp = new javafx.scene.media.MediaPlayer(
                    new javafx.scene.media.Media(new File(path).toURI().toString()));
            mp.setStartTime(Duration.seconds(from));
            mp.setStopTime(Duration.seconds(to));
            mp.currentTimeProperty().addListener((o, ov, nv) -> {
                if (clipPlayer != mp) return;
                clipPlayHead = nv.toSeconds();
                clipDraw();
            });
            mp.setOnEndOfMedia(() -> {
                mp.stop();
                mp.dispose();
                if (clipPlayer != mp) return;
                clipPlayer = null;
                clipPlayHead = to;
                if (clipPlayBtn != null) clipPlayBtn.setText("试听");
                clipDraw();
                updateClipLabels();
            });
            mp.setOnError(() -> clipSetStatus("试听失败：" + mp.getError()));
            clipPlayer = mp;
            clipPlayHead = from;
            if (clipPlayBtn != null) clipPlayBtn.setText("停止");
            clipDraw();
            mp.play();
        } catch (Exception ex) {
            clipSetStatus("试听失败：" + ex.getMessage());
        }
    }

    // ---------- 波形编辑操作（按钮与快捷键共用） ----------

    private void clipSelectAll() {
        double dur = clipDuration();
        if (dur <= 0) return;
        clipSel[0] = 0;
        clipSel[1] = dur;
        updateClipLabels();
        clipDraw();
    }

    private void clipClearSelection() {
        clipSel[0] = clipSel[1] = 0;
        updateClipLabels();
        clipDraw();
    }

    private void clipSetPlayHead(double t) {
        double dur = clipDuration();
        if (dur <= 0) return;
        clipPlayHead = Math.max(0, Math.min(dur, t));
        clipComboSelectCurrent();
        updateClipLabels();
        clipDraw();
    }

    /** 键盘微调播放头：默认 0.1s，按住 Shift 1s */
    private void clipNudge(double delta) {
        double dur = clipDuration();
        if (dur <= 0) return;
        double base = clipPlayHead >= 0 ? clipPlayHead : Math.max(clipSel[0], clipSel[1]);
        clipSetPlayHead(base + delta);
        clipSetStatus("播放头 " + fmtClipTime(clipPlayHead));
    }

    private void clipDeleteSelection() {
        if (clipDuration() <= 0) {
            clipSetStatus("请先导入音频");
            return;
        }
        if (!clipHasSelection()) {
            clipSetStatus("先在波形上拖拽一段（双击片段可整段选中）");
            return;
        }
        int from = clipSelFrom(), to = clipSelTo();
        double at = from / (double) VocalSeparationService.SAMPLE_RATE;
        clipBeginEdit();
        clipDeleteRange(from, to);
        clipSel[0] = clipSel[1] = 0;
        clipPlayHead = Math.min(at, clipDuration());
        clipRefresh();
        clipSetStatus("已删除选中片段（Ctrl+Z 可撤销）");
    }

    private void clipCropToSelection() {
        if (clipDuration() <= 0) {
            clipSetStatus("请先导入音频");
            return;
        }
        if (!clipHasSelection()) {
            clipSetStatus("先在波形上拖拽一段（双击片段可整段选中）");
            return;
        }
        int from = clipSelFrom(), to = clipSelTo();
        clipBeginEdit();
        clipCropRange(from, to);
        clipSel[0] = 0;
        clipSel[1] = clipDuration();
        clipPlayHead = 0;
        clipRefresh();
        clipSetStatus("已裁剪到选区，其余内容已丢弃（Ctrl+Z 可撤销）");
    }

    private void clipMuteSelection() {
        if (clipDuration() <= 0) {
            clipSetStatus("请先导入音频");
            return;
        }
        if (!clipHasSelection()) {
            clipSetStatus("先在波形上拖拽一段");
            return;
        }
        clipBeginEdit();
        clipMuteRange(clipSelFrom(), clipSelTo());
        clipRefresh();
        clipSetStatus("已静音选中片段（Ctrl+Z 可撤销）");
    }

    private void clipCopySelection() {
        float[][] buf = clipCombine();
        if (buf == null) {
            clipSetStatus("请先导入音频");
            return;
        }
        if (!clipHasSelection()) {
            clipSetStatus("先在波形上拖拽一段再复制");
            return;
        }
        clipClipboard = clipCrop(buf, clipSelFrom(), clipSelTo());
        clipSetStatus("已复制 " + fmtClipTime(clipClipboard[0].length / (double) VocalSeparationService.SAMPLE_RATE)
                + "，按 Ctrl+V 粘贴到播放头处");
    }

    private void clipCutSelection() {
        float[][] buf = clipCombine();
        if (buf == null) {
            clipSetStatus("请先导入音频");
            return;
        }
        if (!clipHasSelection()) {
            clipSetStatus("先在波形上拖拽一段再剪切");
            return;
        }
        int from = clipSelFrom(), to = clipSelTo();
        clipClipboard = clipCrop(buf, from, to);
        double at = from / (double) VocalSeparationService.SAMPLE_RATE;
        clipBeginEdit();
        clipDeleteRange(from, to);
        clipSel[0] = clipSel[1] = 0;
        clipPlayHead = Math.min(at, clipDuration());
        clipRefresh();
        clipSetStatus("已剪切 " + fmtClipTime(clipClipboard[0].length / (double) VocalSeparationService.SAMPLE_RATE)
                + "（Ctrl+V 可粘回来）");
    }

    private void clipPaste() {
        if (clipClipboard == null || clipClipboard[0].length == 0) {
            clipSetStatus("剪贴板是空的：先选一段按 Ctrl+C");
            return;
        }
        double dur = clipDuration();
        double at = clipPlayHead >= 0 ? clipPlayHead
                : (clipHasSelection() ? Math.min(clipSel[0], clipSel[1]) : dur);
        clipBeginEdit();
        clipInsert((int) Math.round(at * VocalSeparationService.SAMPLE_RATE), "粘贴片段", clipClipboard);
        double len = clipClipboard[0].length / (double) VocalSeparationService.SAMPLE_RATE;
        clipPlayHead = Math.min(at, clipDuration());
        clipSel[0] = clipPlayHead;
        clipSel[1] = Math.min(clipDuration(), clipPlayHead + len);
        clipRefresh();
        clipSetStatus("已粘贴 " + fmtClipTime(len) + " 到 " + fmtClipTime(at));
    }

    /** 调整片段顺序：delta = -1 上移，+1 下移 */
    private void clipMoveSegment(int delta) {
        int i = clipSegCombo == null ? -1 : clipSegCombo.getSelectionModel().getSelectedIndex();
        if (i < 0 || i >= clipSegments.size()) {
            clipSetStatus("先在下拉框里选一个片段");
            return;
        }
        int j = i + delta;
        if (j < 0 || j >= clipSegments.size()) {
            clipSetStatus(delta < 0 ? "已经是第一个片段了" : "已经是最后一个片段了");
            return;
        }
        clipBeginEdit();
        Collections.swap(clipSegments, i, j);
        clipPlayHead = clipSegStart(j);
        clipRefresh();
        clipSetStatus("已" + (delta < 0 ? "上移" : "下移") + "片段「" + clipSegments.get(j).name + "」（Ctrl+Z 可撤销）");
    }

    private void clipDeleteSegment() {
        int i = clipSegCombo == null ? -1 : clipSegCombo.getSelectionModel().getSelectedIndex();
        if (i < 0 || i >= clipSegments.size()) {
            clipSetStatus("先在下拉框里选一个片段");
            return;
        }
        String name = clipSegments.get(i).name;
        double start = clipSegStart(i);
        clipBeginEdit();
        clipSegments.remove(i);
        clipSel[0] = clipSel[1] = 0;
        clipPlayHead = Math.min(start, clipDuration());
        clipRefresh();
        clipSetStatus("已移除片段「" + name + "」（Ctrl+Z 可撤销）");
    }

    /** 导入音频（可多选）：按选择顺序追加到时间轴末尾 */
    private void clipImport() {
        FileChooser fc = new FileChooser();
        fc.setTitle("导入音频（可多选，按顺序排进时间轴）");
        if (clipLastDir != null && clipLastDir.isDirectory()) fc.setInitialDirectory(clipLastDir);
        fc.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("音频", "*.mp3", "*.wav", "*.flac", "*.m4a", "*.aac", "*.ogg"),
                new FileChooser.ExtensionFilter("全部文件", "*.*"));
        List<File> files = fc.showOpenMultipleDialog(primaryStage);
        if (files == null || files.isEmpty()) return;
        clipLastDir = files.get(0).getParentFile();
        stopClipPlayback();
        final int total = files.size();
        clipSetStatus("正在解析 0/" + total + "…");
        new Thread(() -> {
            int ok = 0;
            StringBuilder fail = new StringBuilder();
            for (int i = 0; i < total; i++) {
                File f = files.get(i);
                final int idx = i + 1;
                Platform.runLater(() -> clipSetStatus("正在解析 " + idx + "/" + total + "：" + f.getName()));
                File wav = null;
                try {
                    wav = FfmpegUtil.toWavStereo(f);          // 统一转 44.1k 立体声，直接拿到可编辑 PCM
                    WavUtil.Wav w = WavUtil.read(wav);
                    int n = w.frames();
                    float[][] st = new float[2][n];
                    for (int k = 0; k < n; k++) {
                        float l = w.channels[0][k];
                        float r = w.channelCount() > 1 ? w.channels[1][k] : l;
                        st[0][k] = l;
                        st[1][k] = r;
                    }
                    final String name = f.getName();
                    // 逐个片段回 UI：不用等全部解析完，时间轴边解析边长
                    Platform.runLater(() -> {
                        clipSegments.add(new ClipSeg(name, st));
                        clipRefresh();
                    });
                    ok++;
                } catch (Exception ex) {
                    if (fail.length() > 0) fail.append("；");
                    fail.append(f.getName()).append("：").append(ex.getMessage());
                } finally {
                    if (wav != null) {
                        //noinspection ResultOfMethodCallIgnored
                        wav.delete();
                    }
                }
            }
            final int okCount = ok;
            Platform.runLater(() -> {
                if (clipSegments.isEmpty()) {
                    clipSetStatus("解析失败：" + fail);
                } else {
                    clipSetStatus("已导入 " + okCount + " 个音频，时间轴 " + clipSegments.size()
                            + " 段 · 总长 " + fmtClipTime(clipDuration())
                            + (fail.length() > 0 ? "（失败：" + fail + "）" : ""));
                }
            });
        }, "clip-import").start();
    }

    /** 导出：有选区导选区，没有就导整条时间轴 */
    private void clipExport() {
        float[][] buf = clipCombine();
        if (buf == null) {
            clipSetStatus("请先导入音频");
            return;
        }
        int from = clipHasSelection() ? clipSelFrom() : 0;
        int to = clipHasSelection() ? clipSelTo() : buf[0].length;
        FileChooser fc = new FileChooser();
        fc.setTitle("导出剪辑结果");
        String base = clipSegments.isEmpty() ? "clip" : clipSegments.get(0).name;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        fc.setInitialFileName(base + "_clip.wav");
        if (clipLastDir != null && clipLastDir.isDirectory()) fc.setInitialDirectory(clipLastDir);
        fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("WAV 音频", "*.wav"));
        File out = fc.showSaveDialog(primaryStage);
        if (out == null) return;
        if (!out.getName().toLowerCase().endsWith(".wav")) out = new File(out.getAbsolutePath() + ".wav");
        final File target = out;
        final float[][] part = clipCrop(buf, from, to);
        clipSetStatus("正在导出…");
        new Thread(() -> {
            try {
                WavUtil.write16(target, part, VocalSeparationService.SAMPLE_RATE);
                Platform.runLater(() -> {
                    clipLastDir = target.getParentFile();
                    clipSetStatus("已导出：" + target.getAbsolutePath());
                });
            } catch (Exception ex) {
                Platform.runLater(() -> clipSetStatus("导出失败：" + ex.getMessage()));
            }
        }, "clip-export").start();
    }

    /** 剪辑面板是否正显示在当前页（它的父链要一路挂在当前页上） */
    private boolean clipPanelActive() {
        if (clipCanvas == null || clipCanvas.getScene() == null) return false;
        Node n = clipCanvas;
        while (n != null) {
            if (n == currentCenterPage) return true;
            n = n.getParent();
        }
        return false;
    }

    /** 剪辑器快捷键：只有剪辑面板正显示在当前页时才响应，切走页面就不抢键 */
    private void handleClipShortcut(KeyEvent e) {
        if (!clipPanelActive()) return;
        // 输入框 / 下拉框 / 滑块有自己的按键语义，别抢
        if (e.getTarget() instanceof TextInputControl
                || e.getTarget() instanceof ComboBoxBase
                || e.getTarget() instanceof Slider) return;
        boolean ctrl = e.isControlDown() || e.isShortcutDown();
        switch (e.getCode()) {
            case SPACE -> {
                clipTogglePlay();
                e.consume();
            }
            case DELETE, BACK_SPACE -> {
                clipDeleteSelection();
                e.consume();
            }
            case ESCAPE -> {
                if (clipDuration() > 0) {
                    clipClearSelection();
                    clipSetStatus("已取消选区");
                    e.consume();
                }
            }
            case LEFT -> {
                clipNudge(e.isShiftDown() ? -1.0 : -0.1);
                e.consume();
            }
            case RIGHT -> {
                clipNudge(e.isShiftDown() ? 1.0 : 0.1);
                e.consume();
            }
            case HOME -> {
                clipSetPlayHead(0);
                e.consume();
            }
            case END -> {
                clipSetPlayHead(clipDuration());
                e.consume();
            }
            case A -> {
                if (ctrl) {
                    clipSelectAll();
                    e.consume();
                }
            }
            case C -> {
                if (ctrl) {
                    clipCopySelection();
                    e.consume();
                }
            }
            case X -> {
                if (ctrl) {
                    clipCutSelection();
                    e.consume();
                }
            }
            case V -> {
                if (ctrl) {
                    clipPaste();
                    e.consume();
                }
            }
            case Z -> {
                if (ctrl) {
                    clipUndoLast();
                    e.consume();
                }
            }
            case S -> {
                if (ctrl) {
                    clipExport();
                    e.consume();
                }
            }
            default -> {
            }
        }
    }

    /** 工具箱「剪辑」卡片：多音频时间轴 + 波形编辑 + 常用剪辑快捷键 */
    private VBox createClipEditorCard() {
        String plainBtnStyle = "-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:6 14;";

        stopClipPlayback();   // 面板重建：先停掉旧试听，避免声音残留

        clipInfoLabel = new Label("");
        clipInfoLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        clipInfoLabel.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(clipInfoLabel, Priority.ALWAYS);

        Button clipPickBtn = new Button("导入音频");
        Button clipClearBtn = new Button("清空时间轴");
        for (Button b : new Button[]{clipPickBtn, clipClearBtn}) {
            b.setStyle(plainBtnStyle);
            attachButtonFx(b);
        }
        clipPickBtn.setOnAction(e -> clipImport());
        clipClearBtn.setOnAction(e -> {
            if (clipSegments.isEmpty()) {
                clipSetStatus("时间轴还是空的");
                return;
            }
            clipBeginEdit();
            clipSegments.clear();
            clipSel[0] = clipSel[1] = 0;
            clipPlayHead = -1;
            clipRefresh();
            clipSetStatus("时间轴已清空（Ctrl+Z 可撤销）");
        });
        HBox clipTopRow = new HBox(10, clipInfoLabel, clipPickBtn, clipClearBtn);
        clipTopRow.setAlignment(Pos.CENTER_LEFT);

        clipCanvas = new Canvas(560, 132);
        clipCanvas.setCursor(Cursor.CROSSHAIR);
        StackPane clipWaveBox = new StackPane(clipCanvas);
        clipWaveBox.setMinHeight(132);
        clipWaveBox.setPrefHeight(132);
        clipWaveBox.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.04)
                + ";-fx-background-radius:8;-fx-border-color:" + theme("cardBorder") + ";-fx-border-radius:8;");
        clipCanvas.widthProperty().bind(clipWaveBox.widthProperty().subtract(2));
        clipCanvas.widthProperty().addListener((o, ov, nv) -> clipDraw());
        clipCanvas.setOnMousePressed(e -> {
            if (clipSegments.isEmpty()) return;
            double t = clipTimeAt(e.getX(), clipCanvas.getWidth(), clipDuration());
            clipDragAnchor = t;
            clipSel[0] = clipSel[1] = t;
            clipPlayHead = t;
            clipComboSelectCurrent();
            updateClipLabels();
            clipDraw();
        });
        clipCanvas.setOnMouseDragged(e -> {
            if (clipDragAnchor < 0 || clipSegments.isEmpty()) return;
            double t = clipTimeAt(e.getX(), clipCanvas.getWidth(), clipDuration());
            clipSel[0] = Math.min(clipDragAnchor, t);
            clipSel[1] = Math.max(clipDragAnchor, t);
            clipPlayHead = t;
            updateClipLabels();
            clipDraw();
        });
        clipCanvas.setOnMouseReleased(e -> clipDragAnchor = -1);
        clipCanvas.setOnMouseClicked(e -> {
            // 双击 = 整段选中：配合「删除 / 上移 / 下移」处理整首歌
            if (e.getClickCount() < 2 || clipSegments.isEmpty()) return;
            double t = clipTimeAt(e.getX(), clipCanvas.getWidth(), clipDuration());
            int i = clipSegIndexAt((int) Math.round(t * VocalSeparationService.SAMPLE_RATE));
            if (i < 0) i = clipSegments.size() - 1;
            double s0 = clipSegStart(i);
            clipSel[0] = s0;
            clipSel[1] = s0 + clipSegments.get(i).frames() / (double) VocalSeparationService.SAMPLE_RATE;
            clipPlayHead = s0;
            clipComboSelectCurrent();
            updateClipLabels();
            clipDraw();
            clipSetStatus("已选中整段「" + clipSegments.get(i).name + "」");
        });

        Label segTitle = new Label("片段");
        segTitle.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        clipSegCombo = new ComboBox<>();
        clipSegCombo.setStyle("-fx-background-radius:6;-fx-pref-width:250;");
        clipSegCombo.getStyleClass().add("pcl-combo");
        clipSegCombo.setPromptText("选择片段");
        bindPopupFade(clipSegCombo);
        bindComboHoverScale(clipSegCombo);
        clipSegCombo.getSelectionModel().selectedIndexProperty().addListener((o, ov, nv) -> {
            if (clipComboSync) return;
            int i = nv == null ? -1 : nv.intValue();
            if (i < 0 || i >= clipSegments.size()) return;
            double s0 = clipSegStart(i);
            clipPlayHead = s0;
            clipSel[0] = s0;
            clipSel[1] = s0 + clipSegments.get(i).frames() / (double) VocalSeparationService.SAMPLE_RATE;
            updateClipLabels();
            clipDraw();
            clipSetStatus("已选中片段「" + clipSegments.get(i).name + "」，可用「上移 / 下移」调顺序");
        });
        Button clipSegUpBtn = new Button("上移");
        Button clipSegDownBtn = new Button("下移");
        Button clipSegDelBtn = new Button("移除片段");
        for (Button b : new Button[]{clipSegUpBtn, clipSegDownBtn, clipSegDelBtn}) {
            b.setStyle(plainBtnStyle);
            attachButtonFx(b);
        }
        clipSegUpBtn.setOnAction(e -> clipMoveSegment(-1));
        clipSegDownBtn.setOnAction(e -> clipMoveSegment(1));
        clipSegDelBtn.setOnAction(e -> clipDeleteSegment());
        HBox clipSegRow = new HBox(8, segTitle, clipSegCombo, clipSegUpBtn, clipSegDownBtn, clipSegDelBtn);
        clipSegRow.setAlignment(Pos.CENTER_LEFT);

        clipSelLabel = new Label("");
        clipSelLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");

        clipPlayBtn = new Button("试听");
        Button clipDelBtn = new Button("删除选区");
        Button clipCropBtn = new Button("裁剪到选区");
        Button clipMuteBtn = new Button("静音选区");
        Button clipCopyBtn = new Button("复制");
        Button clipCutBtn = new Button("剪切");
        Button clipPasteBtn = new Button("粘贴");
        Button clipUndoBtn = new Button("撤销");
        Button clipAllBtn = new Button("全选");
        Button clipClearSelBtn = new Button("取消选区");
        Button clipExportBtn = new Button("导出");
        for (Button b : new Button[]{clipPlayBtn, clipDelBtn, clipCropBtn, clipMuteBtn, clipCopyBtn,
                clipCutBtn, clipPasteBtn, clipUndoBtn, clipAllBtn, clipClearSelBtn}) {
            b.setStyle(plainBtnStyle);
            attachButtonFx(b);
        }
        clipExportBtn.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white;"
                + "-fx-background-radius:6;-fx-padding:6 16;");
        attachButtonFx(clipExportBtn);
        clipPlayBtn.setOnAction(e -> clipTogglePlay());
        clipDelBtn.setOnAction(e -> clipDeleteSelection());
        clipCropBtn.setOnAction(e -> clipCropToSelection());
        clipMuteBtn.setOnAction(e -> clipMuteSelection());
        clipCopyBtn.setOnAction(e -> clipCopySelection());
        clipCutBtn.setOnAction(e -> clipCutSelection());
        clipPasteBtn.setOnAction(e -> clipPaste());
        clipUndoBtn.setOnAction(e -> clipUndoLast());
        clipAllBtn.setOnAction(e -> clipSelectAll());
        clipClearSelBtn.setOnAction(e -> clipClearSelection());
        clipExportBtn.setOnAction(e -> clipExport());
        FlowPane clipActions = new FlowPane(8, 8, clipPlayBtn, clipDelBtn, clipCropBtn, clipMuteBtn,
                clipCopyBtn, clipCutBtn, clipPasteBtn, clipUndoBtn, clipAllBtn, clipClearSelBtn, clipExportBtn);
        clipActions.setPrefWrapLength(520);

        Label clipHint = new Label("快捷键：空格 试听/停止 · Ctrl+Z 撤销 · Delete 删除选区 · Ctrl+X/C/V 剪切/复制/粘贴"
                + " · ←/→ 移动播放头（Shift 大步）· Home/End 首尾 · Esc 取消选区 · Ctrl+S 导出");
        clipHint.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        clipHint.setWrapText(true);

        clipStatusLabel = new Label("");
        clipStatusLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        clipStatusLabel.setWrapText(true);

        VBox box = new VBox(8, clipTopRow, clipWaveBox, clipSegRow, clipSelLabel, clipActions, clipHint, clipStatusLabel);
        VBox.setMargin(box, new Insets(10, 0, 0, 0));
        clipRefresh();     // 用已有状态刷新（切走再切回来时时间轴还在）
        return box;
    }

    /** 峰值包络：固定成 2000 个桶，拖拽选区/播放头时重绘只画这几千个桶，不卡 */
    private static float[][] clipEnvelope(float[][] stereo, int buckets) {
        float[][] env = new float[2][Math.max(1, buckets)];
        if (stereo == null || stereo[0].length == 0) return env;
        int n = stereo[0].length;
        for (int b = 0; b < buckets; b++) {
            int s0 = (int) ((long) b * n / buckets);
            int s1 = (int) ((long) (b + 1) * n / buckets);
            if (s1 <= s0) s1 = s0 + 1;
            float min = 0, max = 0;
            for (int i = s0; i < s1 && i < n; i++) {
                float v = (stereo[0][i] + stereo[1][i]) * 0.5f;
                if (v < min) min = v;
                if (v > max) max = v;
            }
            env[0][b] = min;
            env[1][b] = max;
        }
        return env;
    }

    /** 只保留 [from,to) 这段采样（裁剪 / 拆片段用） */
    private static float[][] clipCrop(float[][] src, int from, int to) {
        int n = src[0].length;
        int a = Math.max(0, Math.min(n, from));
        int b = Math.max(a + 1, Math.min(n, to));
        float[][] out = new float[2][b - a];
        for (int c = 0; c < 2; c++) System.arraycopy(src[c], a, out[c], 0, b - a);
        return out;
    }

    /** 画时间轴：刻度尺 + 片段块 + 峰值包络 + 选区 + 播放头 */
    private void clipDraw() {
        Canvas canvas = clipCanvas;
        if (canvas == null) return;
        double w = canvas.getWidth(), h = canvas.getHeight();
        if (w < 2 || h < 2) return;
        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, w, h);
        final double rulerH = 20;
        double top = rulerH, wh = h - rulerH;
        if (wh < 10) return;
        double midY = top + wh / 2, amp = wh / 2 - 6;
        double dur = clipDuration();

        g.setFill(Color.web(theme("cardHover"), 0.55));
        g.fillRect(0, 0, w, h);
        g.setFill(Color.web(C_PRIMARY, 0.06));
        g.fillRect(0, 0, w, rulerH);
        g.setStroke(Color.web(C_PRIMARY, 0.22));
        g.setLineWidth(1);
        g.strokeLine(0, rulerH - 0.5, w, rulerH - 0.5);

        if (dur <= 0) {
            g.setFill(Color.web(C_SUB, 0.75));
            g.setFont(Font.font("Microsoft YaHei", 11));
            g.fillText("还没有音频：点右上角「导入音频」，可一次选多个按顺序排进时间轴", 10, h / 2 + 4);
            return;
        }

        // 片段块：交替底色 + 文件名 + 分隔线
        long total = Math.max(1, clipFrames());
        int off = 0;
        g.setFont(Font.font("Microsoft YaHei", 9));
        for (int i = 0; i < clipSegments.size(); i++) {
            ClipSeg s = clipSegments.get(i);
            double x0 = w * off / total;
            off += s.frames();
            double x1 = w * off / total;
            if (i % 2 == 1) {
                g.setFill(Color.web(C_PRIMARY, 0.045));
                g.fillRect(x0, top, Math.max(1, x1 - x0), wh);
            }
            if (x1 - x0 > 44) {
                g.setFill(Color.web(C_PRIMARY, 0.55));
                g.fillText(s.name, x0 + 4, top + 11, x1 - x0 - 8);
            }
            if (i > 0) {
                g.setStroke(Color.web(C_PRIMARY, 0.35));
                g.strokeLine(x0 + 0.5, top, x0 + 0.5, h);
            }
        }

        // 刻度尺：按总时长挑一个"好看"的步长，保证标签不挤
        double[] steps = {0.5, 1, 2, 5, 10, 15, 30, 60, 120, 300, 600};
        double step = steps[steps.length - 1];
        for (double s : steps) {
            if (s / dur * w >= 64) {
                step = s;
                break;
            }
        }
        g.setFont(Font.font("Microsoft YaHei", 9));
        for (double t = 0; t <= dur + 1e-6; t += step) {
            double x = Math.min(w - 1, t / dur * w);
            g.setStroke(Color.web(C_PRIMARY, 0.35));
            g.strokeLine(x + 0.5, rulerH - 7, x + 0.5, rulerH - 1);
            g.setStroke(Color.web(C_PRIMARY, 0.07));
            g.strokeLine(x + 0.5, top, x + 0.5, h);
            g.setFill(Color.web(C_SUB, 0.95));
            g.fillText(fmtClipRuler(t), x + 3, 10);
        }

        // 波形
        g.setStroke(Color.web(C_PRIMARY, 0.22));
        g.strokeLine(0, midY, w, midY);
        float[][] env = clipEnv;
        if (env != null && env[0].length > 0) {
            int buckets = env[0].length;
            g.setStroke(Color.web(C_PRIMARY));
            for (int x = 0; x < (int) w; x++) {
                int b0 = (int) ((long) x * buckets / (long) w);
                int b1 = (int) ((long) (x + 1) * buckets / (long) w);
                if (b1 <= b0) b1 = b0 + 1;
                float min = 0, max = 0;
                for (int b = b0; b < b1 && b < buckets; b++) {
                    if (env[0][b] < min) min = env[0][b];
                    if (env[1][b] > max) max = env[1][b];
                }
                double y1 = midY - max * amp;
                double y2 = midY - min * amp;
                g.strokeLine(x + 0.5, y1, x + 0.5, Math.max(y1 + 0.5, y2));
            }
        }

        // 选区 / 播放头
        double a = Math.min(clipSel[0], clipSel[1]), b = Math.max(clipSel[0], clipSel[1]);
        if (b - a > 0.001) {
            double x0 = Math.max(0, Math.min(1, a / dur)) * w;
            double x1 = Math.max(0, Math.min(1, b / dur)) * w;
            g.setFill(Color.web(C_PRIMARY, 0.16));
            g.fillRect(x0, top, Math.max(1, x1 - x0), wh);
            g.setStroke(Color.web(C_PRIMARY, 0.85));
            g.strokeLine(x0, 0, x0, h);
            g.strokeLine(x1, 0, x1, h);
        }
        if (clipPlayHead >= 0) {
            double px = Math.max(0, Math.min(1, clipPlayHead / dur)) * w;
            g.setStroke(themeColor("dangerClose", 0.9));
            g.setLineWidth(1.5);
            g.strokeLine(px, 0, px, h);
            g.setFill(themeColor("dangerClose", 0.95));
            g.fillPolygon(new double[]{px - 4, px + 4, px}, new double[]{0, 0, 6}, 3);
        }
    }

    /** 刻度尺时间文案：整秒用 m:ss，半秒刻度用 m:ss.S */
    private static String fmtClipRuler(double sec) {
        int m = (int) (sec / 60);
        double s = sec - m * 60.0;
        if (Math.abs(s - Math.round(s)) < 0.01) {
            return String.format(java.util.Locale.ROOT, "%d:%02d", m, (int) Math.round(s));
        }
        return String.format(java.util.Locale.ROOT, "%d:%04.1f", m, s);
    }

    /** 画布横坐标 → 时间（秒），越界自动夹到 0..dur */
    private static double clipTimeAt(double x, double width, double dur) {
        if (width <= 1 || dur <= 0) return 0;
        double r = Math.max(0, Math.min(1, x / width));
        return r * dur;
    }

    /** 剪辑面板用时间文案：m:ss.SS */
    private static String fmtClipTime(double sec) {
        if (sec < 0) sec = 0;
        int m = (int) (sec / 60);
        double s = sec - m * 60.0;
        return String.format(java.util.Locale.ROOT, "%d:%05.2f", m, s);
    }

    /** 工具箱面板：勾选播放页当前收藏夹里的歌曲，批量下载 B 站音频到指定目录 */
    private StackPane createToolboxSettingsPanel() {
        VBox content = new VBox(14);
        content.setPadding(new Insets(20, 24, 20, 24));

        String plainBtnStyle = "-fx-background-color:" + C_BTN_BG + ";-fx-text-fill:" + C_PRIMARY
                + ";-fx-background-radius:6;-fx-padding:6 14;";

        // ---- 下载目录 ----
        Label dirLabel = new Label(currentDownloadDir().getAbsolutePath());
        dirLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        dirLabel.setMaxWidth(300);
        Button pickDirBtn = new Button("选择");
        pickDirBtn.setStyle(plainBtnStyle);
        attachButtonFx(pickDirBtn);
        pickDirBtn.setOnAction(e -> {
            javafx.stage.DirectoryChooser dc = new javafx.stage.DirectoryChooser();
            dc.setTitle("选择音乐下载目录");
            File cur = currentDownloadDir();
            if (cur.isDirectory()) dc.setInitialDirectory(cur);
            File f = dc.showDialog(primaryStage);
            if (f != null) {
                downloadDir = f;
                dirLabel.setText(f.getAbsolutePath());
                saveSettings();     // 记住上次选择的目录
            }
        });
        HBox dirBox = new HBox(10, dirLabel, pickDirBtn);
        dirBox.setAlignment(Pos.CENTER_RIGHT);

        // ---- 曲目列表（数据源 = 播放页右侧当前的收藏夹列表） ----
        final List<FavVideo> items = new ArrayList<>();
        final List<boolean[]> states = new ArrayList<>();
        final List<Node> dots = new ArrayList<>();
        VBox listBox = new VBox(2);
        Label countLabel = new Label("");
        countLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");

        final Runnable[] refreshCount = new Runnable[1];
        refreshCount[0] = () -> {
            int n = 0;
            for (boolean[] s : states) if (s[0]) n++;
            countLabel.setText("已选 " + n + " / " + items.size() + " 首");
        };

        final Runnable[] fillList = new Runnable[1];
        fillList[0] = () -> {
            items.clear();
            states.clear();
            dots.clear();
            listBox.getChildren().clear();
            List<FavVideo> src = getCurrentPlaylist();
            if (src != null) {
                for (FavVideo v : src) {
                    if (v == null || v.bvid == null) continue;
                    final boolean[] sel = {false};
                    Node dot = createCustomCheckBox(false, val -> {
                        sel[0] = val;
                        refreshCount[0].run();
                    });
                    Label title = new Label(resolveTitle(v.bvid, v.title));
                    title.setStyle("-fx-text-fill:" + C_TEXT + ";-fx-font-size:13px;");
                    title.setTextOverrun(OverrunStyle.ELLIPSIS);
                    title.setMaxWidth(Double.MAX_VALUE);
                    HBox.setHgrow(title, Priority.ALWAYS);
                    String up = (v.upName == null || v.upName.isBlank()) ? "" : v.upName + "  ·  ";
                    Label meta = new Label(up + v.durationStr());
                    meta.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
                    HBox row = new HBox(10, dot, title, meta);
                    row.setAlignment(Pos.CENTER_LEFT);
                    row.setPadding(new Insets(6, 8, 6, 6));
                    row.setStyle("-fx-background-radius:6;-fx-cursor:hand;");
                    row.setOnMouseEntered(e -> row.setStyle("-fx-background-color:" + rgba(C_PRIMARY, 0.08)
                            + ";-fx-background-radius:6;-fx-cursor:hand;"));
                    row.setOnMouseExited(e -> row.setStyle("-fx-background-radius:6;-fx-cursor:hand;"));
                    row.setOnMouseClicked(e -> {
                        Object t = dot.getProperties().get("toggle");
                        if (t instanceof Runnable r) r.run();
                    });
                    items.add(v);
                    states.add(sel);
                    dots.add(dot);
                    listBox.getChildren().add(row);
                }
            }
            if (items.isEmpty()) {
                Label tip = new Label("当前没有可下载的曲目，请先在歌单页选择一个收藏夹");
                tip.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:12px;");
                tip.setPadding(new Insets(10, 6, 10, 6));
                listBox.getChildren().add(tip);
            }
            animateListRowsIn(listBox);   // 行错峰淡入，载入/刷新时有层次感
            refreshCount[0].run();
        };

        Button allBtn = new Button("全选");
        Button invertBtn = new Button("反选");
        Button noneBtn = new Button("全不选");
        Button refreshBtn = new Button("刷新");
        for (Button b : new Button[]{allBtn, invertBtn, noneBtn, refreshBtn}) {
            b.setStyle(plainBtnStyle);
            attachButtonFx(b);
        }
        // 复选框内部状态与视觉由 toggle 统一维护，这里逐个 flip 即可同步
        allBtn.setOnAction(e -> {
            for (int i = 0; i < states.size(); i++) {
                if (states.get(i)[0]) continue;
                Object t = dots.get(i).getProperties().get("toggle");
                if (t instanceof Runnable r) r.run();
            }
        });
        invertBtn.setOnAction(e -> {
            for (Node dot : dots) {
                Object t = dot.getProperties().get("toggle");
                if (t instanceof Runnable r) r.run();
            }
        });
        noneBtn.setOnAction(e -> {
            for (int i = 0; i < states.size(); i++) {
                if (!states.get(i)[0]) continue;
                Object t = dots.get(i).getProperties().get("toggle");
                if (t instanceof Runnable r) r.run();
            }
        });
        // 刷新：先挂一行「载入中」动画给出反馈，再重建列表（同步重建的话什么都看不到）
        refreshBtn.setOnAction(e -> {
            listBox.getChildren().setAll(createListLoadingRow("正在载入曲目…"));
            countLabel.setText("");
            PauseTransition wait = new PauseTransition(Duration.millis(160));
            wait.setOnFinished(ev -> fillList[0].run());
            wait.play();
        });

        Region toolSp = new Region();
        HBox.setHgrow(toolSp, Priority.ALWAYS);
        HBox toolsBox = new HBox(8, allBtn, invertBtn, noneBtn, refreshBtn, toolSp, countLabel);
        toolsBox.setAlignment(Pos.CENTER_LEFT);
        // 上方「下载目录」行带 1px 分割线，工具条贴线太挤，上下各留一点空隙
        toolsBox.setPadding(new Insets(10, 0, 6, 0));

        ScrollPane listScroll = new ScrollPane(listBox);
        listScroll.setFitToWidth(true);
        listScroll.setPrefViewportHeight(240);
        listScroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;");
        attachSmoothVerticalScroll(listScroll);   // 曲目列表也走缓动滚动，不再一格格硬跳
        attachScrollbarAutoFade(listScroll);      // 滚动条静止时半隐，移入列表再淡入
        StackPane listWrap = wrapWithEdgeFade(listScroll, theme("panel"));   // 列表上下边缘渐隐
        attachBackToTop(listWrap, listScroll);

        // ---- 下载控制 ----
        ProgressBar progress = new ProgressBar(0);
        progress.setPrefWidth(220);
        progress.setStyle("-fx-accent:" + C_PRIMARY + ";");
        progress.setVisible(false);
        progress.setManaged(false);

        Label status = new Label("");
        status.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        status.setWrapText(true);

        // 下载中的载入动画：主题色圆环持续旋转，和进度条一起提示"正在干活"
        StackPane dlSpinner = createRingSpinner(15);

        // 状态文字统一走这里：先压暗再淡回，下载时状态频繁刷新也不会生硬跳字
        java.util.function.Consumer<String> setStatus = msg -> {
            if (msg.equals(status.getText())) return;
            status.setText(msg);
            FadeTransition ft = new FadeTransition(Duration.millis(150), status);
            ft.setFromValue(0.45);
            ft.setToValue(1.0);
            ft.play();
        };

        // 进度条平滑推进：每首歌是一次小步进，动画过渡比直接赋值顺滑
        java.util.function.DoubleConsumer setProgress = p -> {
            Timeline old = (Timeline) progress.getProperties().get("progressTL");
            if (old != null) old.stop();
            Timeline anim = new Timeline(new KeyFrame(Duration.millis(220),
                    new KeyValue(progress.progressProperty(), Math.max(0, Math.min(1, p)), Interpolator.EASE_OUT)));
            progress.getProperties().put("progressTL", anim);
            anim.play();
        };

        Button startBtn = new Button("下载");
        startBtn.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white;"
                + "-fx-background-radius:6;-fx-padding:6 20;");
        attachButtonFx(startBtn);
        Button cancelBtn = new Button("取消");
        cancelBtn.setStyle(plainBtnStyle);
        attachButtonFx(cancelBtn);
        cancelBtn.setVisible(false);
        cancelBtn.setManaged(false);
        cancelBtn.setOnAction(e -> {
            downloadCancel = true;
            setStatus.accept("正在停止…");
        });

        startBtn.setOnAction(e -> {
            if (downloading) return;
            List<FavVideo> picked = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) if (states.get(i)[0]) picked.add(items.get(i));
            if (picked.isEmpty()) {
                setStatus.accept("请先勾选要下载的歌曲");
                return;
            }
            File dir = currentDownloadDir();
            if (!dir.exists() && !dir.mkdirs()) {
                setStatus.accept("无法创建目录：" + dir.getAbsolutePath());
                return;
            }
            downloading = true;
            downloadCancel = false;
            startBtn.setDisable(true);
            startBtn.setText("下载中…");
            setSpinnerActive(dlSpinner, true);
            cancelBtn.setVisible(true);
            cancelBtn.setManaged(true);
            progress.setVisible(true);
            progress.setManaged(true);
            progress.setProgress(0);
            BiliAudioFetcher.setCookie(biliCookie);   // 未登录也能下载，但音质可能受限

            new Thread(() -> {
                int ok = 0, fail = 0, skip = 0;
                for (int i = 0; i < picked.size(); i++) {
                    if (downloadCancel) break;
                    FavVideo v = picked.get(i);
                    final int idx = i;
                    String name = sanitizeFileName(resolveTitle(v.bvid, v.title));
                    File out = new File(dir, name + ".m4a");
                    javafx.application.Platform.runLater(() -> {
                        setProgress.accept(idx / (double) picked.size());
                        setStatus.accept("正在下载 " + (idx + 1) + "/" + picked.size() + "：" + name);
                    });
                    if (out.exists() && out.length() > 0) {
                        skip++;
                        continue;
                    }
                    String saved = BiliAudioFetcher.fetchAndSave(v.bvid, out.getAbsolutePath());
                    if (saved != null) ok++; else fail++;
                }
                final int fOk = ok, fFail = fail, fSkip = skip;
                final boolean cancelled = downloadCancel;
                javafx.application.Platform.runLater(() -> {
                    downloading = false;
                    startBtn.setDisable(false);
                    startBtn.setText("下载");
                    setSpinnerActive(dlSpinner, false);
                    cancelBtn.setVisible(false);
                    cancelBtn.setManaged(false);
                    if (!cancelled) setProgress.accept(1);
                    setStatus.accept((cancelled ? "已取消：" : "完成：")
                            + "成功 " + fOk + " / 跳过 " + fSkip + " / 失败 " + fFail);
                });
            }, "music-download").start();
        });

        // 按钮和进度条单独一行，状态文字放第二行：完成提示带统计信息，
        // 原来挤在同一行会把按钮顶到可视区外
        HBox actionRow = new HBox(10, startBtn, cancelBtn, progress, dlSpinner);
        actionRow.setAlignment(Pos.CENTER_LEFT);
        VBox downloadBox = new VBox(6, actionRow, status);
        // 与上方曲目列表之间留白，避免按钮贴着列表底边
        VBox.setMargin(downloadBox, new Insets(10, 0, 0, 0));

        // ---------- 人声分离 ----------
        final List<File> sepFiles = new ArrayList<>();   // 待分离队列：单个文件或整个文件夹里的音频
        Label sepFileLabel = new Label("未选择文件");
        sepFileLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        sepFileLabel.setMaxWidth(220);
        Button pickAudioBtn = new Button("选择");
        pickAudioBtn.setStyle(plainBtnStyle);
        attachButtonFx(pickAudioBtn);
        pickAudioBtn.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.setTitle("选择要分离的音频");
            fc.getExtensionFilters().addAll(
                    new FileChooser.ExtensionFilter("音频", "*.mp3", "*.wav", "*.flac", "*.m4a", "*.aac", "*.ogg"),
                    new FileChooser.ExtensionFilter("全部文件", "*.*"));
            File f = fc.showOpenDialog(primaryStage);
            if (f != null) {
                sepFiles.clear();
                sepFiles.add(f);
                sepFileLabel.setText(f.getName());
            }
        });
        // 选整个文件夹：把里面的音频一次性加入队列，按文件名顺序批量分离
        Button pickFolderBtn = new Button("选文件夹");
        pickFolderBtn.setStyle(plainBtnStyle);
        attachButtonFx(pickFolderBtn);
        pickFolderBtn.setOnAction(e -> {
            javafx.stage.DirectoryChooser dc = new javafx.stage.DirectoryChooser();
            dc.setTitle("选择要批量分离的文件夹");
            File cur = currentSeparationOutDir();
            if (cur.isDirectory()) dc.setInitialDirectory(cur.getParentFile());
            File dir = dc.showDialog(primaryStage);
            if (dir == null) return;
            sepFiles.clear();
            sepFiles.addAll(listAudioFiles(dir));
            sepFileLabel.setText(sepFiles.isEmpty()
                    ? "该文件夹里没有可分离的音频"
                    : dir.getName() + "（" + sepFiles.size() + " 个音频）");
        });
        HBox sepFileBox = new HBox(10, sepFileLabel, pickAudioBtn, pickFolderBtn);
        sepFileBox.setAlignment(Pos.CENTER_RIGHT);

        ComboBox<SeparationModel> modelBox = new ComboBox<>();
        modelBox.getItems().addAll(SeparationModel.values());
        modelBox.getSelectionModel().selectFirst();
        modelBox.setPrefWidth(160);
        // 与设置页其他下拉框保持同一套样式与动效
        modelBox.getStyleClass().add("pcl-combo");
        bindPopupFade(modelBox);
        bindComboHoverScale(modelBox);
        Button modelsDirBtn = new Button("目录");
        modelsDirBtn.setStyle(plainBtnStyle);
        attachButtonFx(modelsDirBtn);
        modelsDirBtn.setOnAction(e -> openInExplorer(separationService().getModelsDirectory().toFile()));
        Label modelStatus = new Label("");
        modelStatus.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        modelStatus.setMaxWidth(190);
        HBox sepModelBox = new HBox(10, modelStatus, modelBox, modelsDirBtn);
        sepModelBox.setAlignment(Pos.CENTER_RIGHT);

        // 模型状态由后台下载状态驱动：下载线程与面板解耦，关掉设置页也在下，再进来接着显示
        sepModelStatusLabel = modelStatus;
        sepPanelSelectedModel = modelBox.getValue();
        modelStatus.setOnMouseClicked(e -> {
            String t = modelStatus.getText();
            if (t.startsWith("下载失败") || t.startsWith("点击下载")) startModelDownload(sepPanelSelectedModel);
        });
        // 可点击时悬停变主题色，移开恢复
        modelStatus.setOnMouseEntered(e -> {
            String t = modelStatus.getText();
            if (t.startsWith("点击下载") || t.startsWith("下载失败")) {
                modelStatus.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;");
            }
        });
        modelStatus.setOnMouseExited(e -> refreshSepModelStatus(sepPanelSelectedModel));
        modelBox.valueProperty().addListener((o, ov, nv) -> {
            sepPanelSelectedModel = nv;
            // 选中未下载的模型自动开始下载；初始进入页面时由下面的 refresh 只显示"点击下载"
            if (nv != null && !separating && separationService().getModelFile(nv) == null) {
                startModelDownload(nv);
            }
            refreshSepModelStatus(nv);
        });
        refreshSepModelStatus(modelBox.getValue());

        // 分离输出目录：默认 音乐/分离结果，可改并记住
        Label sepOutLabel = new Label(currentSeparationOutDir().getAbsolutePath());
        sepOutLabel.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        sepOutLabel.setMaxWidth(300);
        Button sepOutBtn = new Button("选择");
        sepOutBtn.setStyle(plainBtnStyle);
        attachButtonFx(sepOutBtn);
        sepOutBtn.setOnAction(e -> {
            javafx.stage.DirectoryChooser dc = new javafx.stage.DirectoryChooser();
            dc.setTitle("选择人声分离输出目录");
            File cur = currentSeparationOutDir();
            if (cur.isDirectory()) dc.setInitialDirectory(cur);
            File f = dc.showDialog(primaryStage);
            if (f != null) {
                separationOutDir = f;
                sepOutLabel.setText(f.getAbsolutePath());
                saveSettings();
            }
        });
        HBox sepOutBox = new HBox(10, sepOutLabel, sepOutBtn);
        sepOutBox.setAlignment(Pos.CENTER_RIGHT);

        // FFmpeg：优先用安装目录/bin 下自带的，缺失时可一键下载（约 100–200MB）
        boolean ffReady = FfmpegUtil.isAvailable();
        Label ffmpegLabel = new Label(ffReady ? "已就绪" : "未下载（约 100–200MB）");
        ffmpegLabel.setStyle("-fx-text-fill:" + (ffReady ? C_SUB : C_PRIMARY) + ";-fx-font-size:11px;");
        ffmpegLabel.setMaxWidth(220);
        Button dlFfmpegBtn = new Button(ffReady ? "重新下载" : "下载");
        dlFfmpegBtn.setStyle(plainBtnStyle);
        attachButtonFx(dlFfmpegBtn);
        dlFfmpegBtn.setOnAction(e -> {
            dlFfmpegBtn.setDisable(true);
            ffmpegLabel.setText("开始下载…");
            new Thread(() -> {
                try {
                    FfmpegUtil.download(p -> javafx.application.Platform.runLater(
                            () -> ffmpegLabel.setText("下载中 " + Math.round(p * 100) + "%")));
                    javafx.application.Platform.runLater(() -> {
                        ffmpegLabel.setText("已就绪");
                        dlFfmpegBtn.setText("重新下载");
                        dlFfmpegBtn.setDisable(false);
                    });
                } catch (Exception ex) {
                    String msg = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                    javafx.application.Platform.runLater(() -> {
                        ffmpegLabel.setText("下载失败：" + msg);
                        dlFfmpegBtn.setDisable(false);
                    });
                }
            }, "ffmpeg-download").start();
        });
        HBox ffmpegBox = new HBox(10, ffmpegLabel, dlFfmpegBtn);
        ffmpegBox.setAlignment(Pos.CENTER_RIGHT);

        ProgressBar sepProgress = new ProgressBar(0);
        sepProgress.setPrefWidth(180);
        sepProgress.setStyle("-fx-accent:" + C_PRIMARY + ";");
        sepProgress.setVisible(false);
        sepProgress.setManaged(false);
        Button sepStartBtn = new Button("分离");
        sepStartBtn.setStyle("-fx-background-color:" + C_PRIMARY + ";-fx-text-fill:white;"
                + "-fx-background-radius:6;-fx-padding:6 20;");
        attachButtonFx(sepStartBtn);
        Label sepStatus = new Label("");
        sepStatus.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
        sepStatus.setWrapText(true);
        Button sepCancelBtn = new Button("取消");
        sepCancelBtn.setStyle(plainBtnStyle);
        attachButtonFx(sepCancelBtn);
        sepCancelBtn.setVisible(false);
        sepCancelBtn.setManaged(false);
        sepCancelBtn.setOnAction(e -> {
            separationService().cancel();
            sepStatus.setText("正在停止…");
        });

        sepStartBtn.setOnAction(e -> {
            if (separating) return;
            if (sepFiles.isEmpty()) {
                sepStatus.setText("请先选择要分离的音频文件或文件夹");
                return;
            }
            SeparationModel model = modelBox.getValue();
            if (model == null) {
                sepStatus.setText("请选择分离模型");
                return;
            }
            if (!FfmpegUtil.isAvailable()) {
                sepStatus.setText("缺少 FFmpeg，请在上方「FFmpeg」一行点「下载」后再试");
                return;
            }
            final List<File> queue = new ArrayList<>(sepFiles);
            final File outDir = currentSeparationOutDir();
            separating = true;
            sepStartBtn.setDisable(true);
            sepCancelBtn.setVisible(true);
            sepCancelBtn.setManaged(true);
            sepProgress.setVisible(true);
            sepProgress.setManaged(true);
            sepProgress.setProgress(0);
            sepStatus.setText(queue.size() == 1
                    ? "正在分离，首次会加载模型，请稍候…"
                    : "开始批量分离 " + queue.size() + " 个文件（首次会加载模型）…");
            new Thread(() -> {
                int ok = 0, fail = 0, consecutiveFail = 0;
                String lastErr = null;
                boolean cancelled = false;
                for (int i = 0; i < queue.size(); i++) {
                    // 取消可能正好落在两个文件之间：先看一眼标记，别再多处理一首
                    if (separationService().isCancelled()) { cancelled = true; break; }
                    File in = queue.get(i);
                    final int idx = i, total = queue.size();
                    javafx.application.Platform.runLater(() -> sepStatus.setText(total == 1
                            ? "正在分离：" + in.getName()
                            : "正在分离 " + (idx + 1) + "/" + total + "：" + in.getName()));
                    try {
                        separationService().separate(in, model, outDir, p -> {
                            double done = (idx + Math.max(0, Math.min(1, p))) / total;
                            javafx.application.Platform.runLater(() -> sepProgress.setProgress(done));
                        });
                        ok++;
                        consecutiveFail = 0;
                    } catch (InterruptedException ie) {
                        cancelled = true;
                        break;
                    } catch (Exception ex) {
                        fail++;
                        consecutiveFail++;
                        lastErr = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                        if (consecutiveFail >= 3) break;   // 连续失败多半是模型/环境问题，别死磕
                    }
                }
                final int fOk = ok, fFail = fail, fTotal = queue.size();
                final boolean fCancelled = cancelled;
                final String fErr = lastErr;
                javafx.application.Platform.runLater(() -> {
                    if (!fCancelled) sepProgress.setProgress(1);
                    if (fCancelled) {
                        sepStatus.setText("已取消：成功 " + fOk + " / 失败 " + fFail);
                    } else if (fFail == 0) {
                        sepStatus.setText("完成：共 " + fOk + " 个文件（" + outDir.getAbsolutePath() + "）");
                    } else {
                        sepStatus.setText("完成：成功 " + fOk + " / 失败 " + fFail + "（共 " + fTotal + "）"
                                + (fErr != null ? "，最后错误：" + fErr : ""));
                    }
                    separating = false;
                    sepStartBtn.setDisable(false);
                    sepCancelBtn.setVisible(false);
                    sepCancelBtn.setManaged(false);
                });
            }, "vocal-separate").start();
        });

        Button resultDirBtn = new Button("目录");
        resultDirBtn.setStyle(plainBtnStyle);
        attachButtonFx(resultDirBtn);
        resultDirBtn.setOnAction(e -> openInExplorer(currentSeparationOutDir()));
        HBox sepActionRow = new HBox(10, sepStartBtn, sepCancelBtn, sepProgress, resultDirBtn);
        sepActionRow.setAlignment(Pos.CENTER_LEFT);
        VBox sepBox = new VBox(6, sepActionRow, sepStatus);
        VBox.setMargin(sepBox, new Insets(10, 0, 0, 0));

        // ---------- 剪辑（多片段时间轴） ----------
        VBox clipBox = createClipEditorCard();

        fillList[0].run();

        content.getChildren().addAll(
                createSettingsCard("音乐下载",
                        createSettingRow("下载目录", "", dirBox),
                        toolsBox,
                        listWrap,
                        downloadBox),
                createSettingsCard("人声分离",
                        createSettingRow("音频文件", "", sepFileBox),
                        createSettingRow("输出目录", "", sepOutBox),
                        createSettingRow("FFmpeg", "", ffmpegBox),
                        createSettingRow("模型", "", sepModelBox),
                        sepBox),
                createSettingsCard("剪辑", clipBox));
        return wrapSettingsScroll(content);
    }

    /** 人声分离输出目录（未选择时用默认 音乐/分离结果） */
    private File currentSeparationOutDir() {
        if (separationOutDir == null) separationOutDir = VocalSeparationService.defaultOutDir();
        return separationOutDir;
    }

    /** 后台下载模型：线程独立于面板，关掉设置页后继续下，重新进入可恢复显示进度 */
    private void startModelDownload(SeparationModel m) {
        if (m == null) return;
        if (separationService().getModelFile(m) != null) return;
        if (!modelDownloading.add(m.fileName())) return;   // 已经在下了
        modelDownloadError.remove(m.fileName());
        modelDownloadProgress.put(m.fileName(), 0.0);
        refreshSepModelStatus(m);
        new Thread(() -> {
            try {
                separationService().ensureModel(m, p -> {
                    modelDownloadProgress.put(m.fileName(), p);
                    javafx.application.Platform.runLater(() -> refreshSepModelStatus(m));
                });
            } catch (Exception ex) {
                String msg = ex.getMessage() == null ? ex.toString() : ex.getMessage();
                System.out.println("[separate] 模型下载失败：" + msg);
                modelDownloadError.put(m.fileName(), msg);
            } finally {
                modelDownloading.remove(m.fileName());
                javafx.application.Platform.runLater(() -> refreshSepModelStatus(m));
            }
        }, "model-download-" + m.fileName()).start();
    }

    /** 按后台下载状态刷新面板上的模型提示（面板已重建时只更新最新那个） */
    private void refreshSepModelStatus(SeparationModel m) {
        Label lbl = sepModelStatusLabel;
        if (lbl == null || m == null || m != sepPanelSelectedModel) return;
        if (separationService().getModelFile(m) != null) {
            lbl.setText("已下载");
            lbl.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
            lbl.setCursor(Cursor.DEFAULT);
        } else if (modelDownloading.contains(m.fileName())) {
            double p = modelDownloadProgress.getOrDefault(m.fileName(), 0.0);
            lbl.setText("下载中 " + Math.round(p * 100) + "%");
            lbl.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;");
            lbl.setCursor(Cursor.DEFAULT);
        } else if (modelDownloadError.containsKey(m.fileName())) {
            lbl.setText("下载失败，点此重试");
            lbl.setStyle("-fx-text-fill:" + C_PRIMARY + ";-fx-font-size:11px;");
            lbl.setCursor(Cursor.HAND);
        } else {
            lbl.setText("点击下载");
            lbl.setStyle("-fx-text-fill:" + C_SUB + ";-fx-font-size:11px;");
            lbl.setCursor(Cursor.HAND);
        }
    }

    // ===== 辅助：包装滚动面板 =====
    private StackPane wrapSettingsScroll(VBox content) {
        // 背景透明：白底由底层 centerWhiteBg 提供（受白色底不透明度设置控制），
        // ScrollPane 默认浅灰内背景会透出，故显式置透明，不再用不透明 C_PANEL 覆盖
        content.setStyle("-fx-background-color:transparent;");
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.setStyle("-fx-background-color:transparent;-fx-background:transparent;");
        attachSmoothVerticalScroll(scroll);   // 设置页滚动也走平滑动画
        attachScrollbarAutoFade(scroll);      // 滚动条静止时半隐，鼠标移入页面再淡入
        return wrapWithEdgeFade(scroll, C_PANEL);   // 上下边缘随滚动淡入淡出
    }

    // ===== Slider 已播放部分淡蓝色填充（通用版）=====
    private void setupSliderTrackFill(Slider slider) {
        Runnable updateTrack = () -> {
            double min = slider.getMin();
            double max = slider.getMax();
            double val = slider.getValue();
            double range = max - min;
            double ratio = range > 0 ? Math.max(0, Math.min(1, (val - min) / range)) : 0;
            int pct = (int)(ratio * 100);
            // 关键：value 每秒变好几次，但百分比在同一整数位内不变。
            // 不做这道去重就会每帧重写 CSS 渐变 → CSS 重解析 + 父链重排，播放时进度条持续发顿。
            if ((int) slider.getProperties().getOrDefault("trackPct", -1) == pct) return;
            slider.getProperties().put("trackPct", pct);
            Node trackNode = slider.lookup(".track");
            if (trackNode instanceof Region track) {
                track.setStyle(
                        "-fx-background-color: linear-gradient(to right, " + theme("sliderTrackActive") + " " + pct + "%, " + theme("divider") + " " + pct + "%);"
                                + "-fx-background-radius: 3px;"
                                + "-fx-pref-height: 6px;"
                );
            }
        };
        // 悬停平滑放大圆（用 Scale 变换：纯视觉、不受 Slider 内容区高度限制，故不会被裁切）
        Runnable attachHover = () -> {
            Node thumbNode = slider.lookup(".thumb");
            if (!(thumbNode instanceof Region thumb)) return;
            slider.setOnMouseEntered(e -> animateThumbScale(thumb, 1.1, true));
            slider.setOnMouseExited(e -> animateThumbScale(thumb, 1.0, false));
        };
        slider.skinProperty().addListener((obs, o, n) -> {
            if (n != null) { Platform.runLater(updateTrack); Platform.runLater(attachHover); }
        });
        slider.valueProperty().addListener((obs, o, n) -> updateTrack.run());
        slider.maxProperty().addListener((obs, o, n) -> updateTrack.run());
        if (slider.getSkin() != null) { Platform.runLater(updateTrack); Platform.runLater(attachHover); }
    }

    // 平滑过渡圆的大小：悬停放大到 target（默认 1.18≈16.5px 等效），离开还原。同时切换悬停配色。
    private void animateThumbScale(Region thumb, double target, boolean hover) {
        Timeline tl = (Timeline) thumb.getProperties().get("hoverScaleTL");
        if (tl != null) tl.stop();
        tl = new Timeline(new KeyFrame(Duration.millis(150),
                new KeyValue(thumb.scaleXProperty(), target, Interpolator.EASE_BOTH),
                new KeyValue(thumb.scaleYProperty(), target, Interpolator.EASE_BOTH)));
        thumb.getProperties().put("hoverScaleTL", tl);
        // 悬停配色交给 CSS 的 `.progress-slider:hover > .thumb` 处理。
        // 原来这里 setStyle(hover ? 深蓝 : "")，离开时清空整串内联样式会引发额外的 CSS 过程和两级跳变。
        tl.play();
    }

    // ===== 左侧播放器灵动交互辅助（全部为纯变换/特效，不改变布局）=====
    private void animateScale(Node node, double target, int ms) {
        Timeline tl = (Timeline) node.getProperties().get("scaleTL");
        if (tl != null) tl.stop();
        tl = new Timeline(new KeyFrame(Duration.millis(ms),
                new KeyValue(node.scaleXProperty(), target, Interpolator.EASE_BOTH),
                new KeyValue(node.scaleYProperty(), target, Interpolator.EASE_BOTH)));
        node.getProperties().put("scaleTL", tl);
        tl.play();
    }

    // 圆形按钮悬停：平滑放大 + 浮起阴影（离开还原）
    private void attachBtnHover(Button btn) {
        DropShadow sh = new DropShadow(0, 0, 0, Color.rgb(25, 118, 210, 0.35));
        btn.setEffect(sh);
        btn.setOnMouseEntered(e -> { animateScale(btn, 1.03, 140); animateEffectRadius(btn, sh, 5); });
        btn.setOnMouseExited(e -> { animateScale(btn, 1.0, 140); animateEffectRadius(btn, sh, 0); });
    }

    /**
     * 统一的按钮交互动效：手型光标 + 悬停轻微放大 + 按下缩小。
     * 之前很多按钮只做了 hover、完全没有按压反馈，点了没感觉；这里一次性补齐。
     * 全部走 animateScale（复用同一个 scaleTL），避免和 attachBtnHover 各自 new 动画互相打断。
     */
    private void attachButtonFx(Button btn) {
        btn.setCursor(Cursor.HAND);
        // 幅度略放大、时长放慢：悬停轻轻鼓起，按下有明显但柔和的回弹
        btn.setOnMouseEntered(e -> animateScale(btn, 1.045, 180));
        btn.setOnMouseExited(e -> animateScale(btn, 1.0, 200));
        btn.setOnMousePressed(e -> animateScale(btn, 0.94, 90));
        btn.setOnMouseReleased(e -> animateScale(btn, btn.isHover() ? 1.045 : 1.0, 130));
    }

    private void animateEffectRadius(Button btn, DropShadow sh, double r) {
        Timeline tl = (Timeline) btn.getProperties().get("effTL");
        if (tl != null) tl.stop();
        tl = new Timeline(new KeyFrame(Duration.millis(160), new KeyValue(sh.radiusProperty(), r, Interpolator.EASE_BOTH)));
        btn.getProperties().put("effTL", tl);
        tl.play();
    }

    private void setCoverShadow(boolean on) {
        if (coverShadow == null) return;
        Timeline tl = (Timeline) leftCoverFrame.getProperties().get("coverShadowTL");
        if (tl != null) tl.stop();
        tl = new Timeline(new KeyFrame(Duration.millis(200),
                new KeyValue(coverShadow.radiusProperty(), on ? 18 : 0, Interpolator.EASE_BOTH),
                new KeyValue(coverShadow.offsetYProperty(), on ? 6 : 0, Interpolator.EASE_BOTH)));
        leftCoverFrame.getProperties().put("coverShadowTL", tl);
        tl.play();
    }

    // 播放时封面缓慢"呼吸"（1.0↔1.018 循环，3.4 秒一个来回），悬停时暂停、离开后恢复
    private void startCoverBreath() {
        if (leftCoverFrame == null) return;
        if (coverBreathTl != null) coverBreathTl.stop();
        coverBreathTl = new Timeline(
                new KeyFrame(Duration.ZERO, new KeyValue(leftCoverFrame.scaleXProperty(), 1.0), new KeyValue(leftCoverFrame.scaleYProperty(), 1.0)),
                new KeyFrame(Duration.millis(1700), new KeyValue(leftCoverFrame.scaleXProperty(), 1.018, Interpolator.EASE_BOTH), new KeyValue(leftCoverFrame.scaleYProperty(), 1.018, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(3400), new KeyValue(leftCoverFrame.scaleXProperty(), 1.0, Interpolator.EASE_BOTH), new KeyValue(leftCoverFrame.scaleYProperty(), 1.0, Interpolator.EASE_BOTH)));
        coverBreathTl.setCycleCount(Timeline.INDEFINITE);
        coverBreathTl.play();
        coverBreathing = true;
    }

    private void stopCoverBreath() {
        if (coverBreathTl != null) { coverBreathTl.stop(); coverBreathTl = null; }
        coverBreathing = false;
    }

    private void updateCoverBreath() {
        boolean playing = audioPlayer != null && audioPlayer.isPlaying();
        if (playing && !coverBreathing) startCoverBreath();
        else if (!playing && coverBreathing) stopCoverBreath();
    }

    // 切歌时标题/歌手淡入 + 轻微上滑（上浮行程拉大、收尾更慢，换歌更有"落下来"的实感）
    private void animateLeftMetaIn() {
        if (leftInfo == null) return;
        Timeline tl = (Timeline) leftInfo.getProperties().get("metaTL");
        if (tl != null) tl.stop();
        tl = new Timeline(
                new KeyFrame(Duration.ZERO,
                        new KeyValue(leftInfo.opacityProperty(), 0),
                        new KeyValue(leftInfo.translateYProperty(), 14, Interpolator.EASE_BOTH)),
                new KeyFrame(Duration.millis(240),
                        new KeyValue(leftInfo.opacityProperty(), 1, Interpolator.EASE_OUT)),
                new KeyFrame(Duration.millis(400),
                        new KeyValue(leftInfo.translateYProperty(), 0, Interpolator.EASE_BOTH)));
        leftInfo.getProperties().put("metaTL", tl);
        tl.play();
    }

    private boolean isInteractive(Node n) {
        while (n != null) {
            if (n instanceof Button || n instanceof ToggleButton || n instanceof NavButton || n instanceof TextInputControl) return true;
            n = n.getParent();
        }
        return false;
    }

    private class NavButton extends HBox {
        private final ToggleButton toggle;
        private final Label text;
        private Timeline anim;
        private final ObjectProperty<Color> bgColor = new SimpleObjectProperty<>(NAV_BG_TRANSPARENT);

        NavButton(String label, boolean active) {
            setAlignment(Pos.CENTER);
            setMinHeight(27); setPrefHeight(27); setMaxHeight(27);
            setPadding(new Insets(0, 15, 0, 15));
            setBackground(Background.EMPTY);
            bgColor.addListener((obs, o, n) -> applyBackground(n, 14));
            toggle = new ToggleButton(); toggle.setSelected(active); toggle.setVisible(false); toggle.setManaged(false);
            text = new Label(label);
            text.setStyle("-fx-font-size:" + scaledPx(13) + "px;-fx-font-weight:" + (active ? "bold" : "normal") + ";");
            text.setTextFill(active ? NAV_TEXT_ACTIVE : NAV_TEXT_INACTIVE);
            if (active) bgColor.set(NAV_BG_ACTIVE);
            getChildren().addAll(text, toggle);
            setOnMousePressed(e -> { animateScale(text, 0.96, 80); e.consume(); });
            setOnMouseReleased(e -> animateScale(text, isHover() ? 1.05 : 1.0, 150));
            setOnMouseClicked(e -> toggle.setSelected(true));
            toggle.selectedProperty().addListener((obs, o, n) -> animateTo(n));
            // 悬停/移出时给文字一点点缩放，配合底色渐变，导航更"活"
            setOnMouseEntered(e -> { if (!toggle.isSelected()) animateBgTo(NAV_BG_HOVER, 160); animateScale(text, 1.05, 180); });
            setOnMouseExited(e -> { if (!toggle.isSelected()) animateBgTo(NAV_BG_TRANSPARENT, 220); animateScale(text, 1.0, 200); });
            setCursor(Cursor.HAND);
        }

        ToggleButton getToggle() { return toggle; }

        /** 主题切换后按当前选中状态重新套用配色（否则要手动点一下才更新） */
        void refreshTheme() {
            boolean active = toggle.isSelected();
            text.setFont(Font.font(Font.getDefault().getFamily(),
                    active ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
            text.setTextFill(active ? NAV_TEXT_ACTIVE : NAV_TEXT_INACTIVE);
            bgColor.set(active ? NAV_BG_ACTIVE : NAV_BG_TRANSPARENT);
        }

        /** 窗口尺寸变化后按倍率刷新导航文字字号（字重跟随选中态） */
        void refreshFontScale(double scale) {
            text.setFont(Font.font(Font.getDefault().getFamily(),
                    toggle.isSelected() ? FontWeight.BOLD : FontWeight.NORMAL, 13 * scale));
        }

        private void animateTo(boolean active) {
            Color tBg = active ? NAV_BG_ACTIVE : NAV_BG_TRANSPARENT, tFg = active ? NAV_TEXT_ACTIVE : NAV_TEXT_INACTIVE;
            text.setFont(Font.font(Font.getDefault().getFamily(), active ? FontWeight.BOLD : FontWeight.NORMAL, 13 * uiFontScale));
            if (anim != null) anim.stop();
            Color sBg = bgColor.get(), sFg = (Color) text.getTextFill();
            anim = new Timeline(new KeyFrame(Duration.ZERO, new KeyValue(bgColor, sBg, Interpolator.EASE_BOTH), new KeyValue(text.textFillProperty(), sFg, Interpolator.EASE_BOTH)), new KeyFrame(Duration.millis(180), new KeyValue(bgColor, tBg, Interpolator.EASE_BOTH), new KeyValue(text.textFillProperty(), tFg, Interpolator.EASE_BOTH)));
            anim.play();
        }

        private void applyBackground(Color c, double r) {
            if (c == null || c.getOpacity() < 0.02) { setBackground(Background.EMPTY); return; }
            setBackground(new Background(new BackgroundFill(c, new CornerRadii(r), Insets.EMPTY)));
        }

        private Timeline hoverAnim;

        /**
         * hover 底色渐变。选中态 animateTo 已有 180ms 过渡，而 hover 原来是直接 applyBackground 瞬变，
         * 同一个控件两种节奏、观感割裂。这里改为动画 bgColor，缓动与选中切换一致。
         */
        private void animateBgTo(Color target, int ms) {
            if (anim != null) anim.stop();          // 避免与选中切换动画同时写 bgColor
            if (hoverAnim != null) hoverAnim.stop();
            Color sBg = bgColor.get();
            hoverAnim = new Timeline(
                    new KeyFrame(Duration.ZERO, new KeyValue(bgColor, sBg, Interpolator.EASE_OUT)),
                    new KeyFrame(Duration.millis(ms), new KeyValue(bgColor, target, Interpolator.EASE_OUT)));
            hoverAnim.play();
        }
    }

    // ==================== Cookie 加密存储 ====================
    /** 加密 cookie 的文件头：带此前缀按密文解析；老版本留下的明文文件读到时自动转成加密 */
    private static final byte[] COOKIE_MAGIC = {'P', 'C', 'L', 'C', '1'};

    private void saveCookie(String cookie) {
        try {
            Path p = Paths.get(COOKIE_FILE);
            Files.createDirectories(p.getParent());
            byte[] plain = cookie == null ? new byte[0] : cookie.getBytes(StandardCharsets.UTF_8);
            byte[] enc = encryptCookie(plain);
            byte[] out = new byte[COOKIE_MAGIC.length + enc.length];
            System.arraycopy(COOKIE_MAGIC, 0, out, 0, COOKIE_MAGIC.length);
            System.arraycopy(enc, 0, out, COOKIE_MAGIC.length, enc.length);
            Files.write(p, out);
        } catch (Exception e) { System.out.println("⚠ 保存 cookie 失败: " + e.getMessage()); }
    }

    private String loadCookie() {
        try {
            Path p = Paths.get(COOKIE_FILE);
            if (!Files.exists(p)) return null;
            byte[] raw = Files.readAllBytes(p);
            if (raw.length == 0) return null;
            if (hasCookieMagic(raw)) {
                byte[] enc = Arrays.copyOfRange(raw, COOKIE_MAGIC.length, raw.length);
                String c = new String(decryptCookie(enc), StandardCharsets.UTF_8);
                return c.isBlank() ? null : c;
            }
            // 老版本明文：读到就顺手转成加密，之后磁盘上不再有明文登录态
            String legacy = new String(raw, StandardCharsets.UTF_8);
            if (!legacy.isBlank()) {
                saveCookie(legacy);
                System.out.println("[cookie] 已把明文登录态转为加密存储");
                return legacy;
            }
        } catch (Exception e) {
            System.out.println("⚠ 读取 cookie 失败（可能换了 Windows 用户/机器），请重新登录: " + e.getMessage());
        }
        return null;
    }

    private static boolean hasCookieMagic(byte[] raw) {
        if (raw.length < COOKIE_MAGIC.length) return false;
        for (int i = 0; i < COOKIE_MAGIC.length; i++) if (raw[i] != COOKIE_MAGIC[i]) return false;
        return true;
    }

    /** 加密：Windows 优先用系统 DPAPI（绑定当前用户，复制文件到别的用户/机器解不开）；其它平台退回 AES-GCM */
    private static byte[] encryptCookie(byte[] plain) throws Exception {
        if (isWindows()) {
            try {
                return com.sun.jna.platform.win32.Crypt32Util.cryptProtectData(plain);
            } catch (Throwable t) {
                System.out.println("[cookie] DPAPI 不可用，改用 AES 加密: " + t.getMessage());
            }
        }
        return aesGcm(true, plain);
    }

    private static byte[] decryptCookie(byte[] enc) throws Exception {
        if (isWindows()) {
            try {
                return com.sun.jna.platform.win32.Crypt32Util.cryptUnprotectData(enc);
            } catch (Throwable ignore) {
                // 不是本机/本用户加密的密文，接着用 AES 试一次
            }
        }
        return aesGcm(false, enc);
    }

    /** AES-GCM：密钥由「用户名 + 系统 + 用户目录」散列得到；输出 iv(12 字节) + 密文（含认证标签） */
    private static byte[] aesGcm(boolean encrypt, byte[] in) throws Exception {
        byte[] key = aesCookieKey();
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        if (encrypt) {
            byte[] iv = new byte[12];
            new java.security.SecureRandom().nextBytes(iv);
            c.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, "AES"),
                    new javax.crypto.spec.GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(in);
            byte[] out = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(ct, 0, out, iv.length, ct.length);
            return out;
        }
        if (in.length <= 12) throw new IllegalArgumentException("cookie 密文过短");
        byte[] iv = Arrays.copyOf(in, 12);
        c.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, "AES"),
                new javax.crypto.spec.GCMParameterSpec(128, iv));
        return c.doFinal(in, 12, in.length - 12);
    }

    private static byte[] aesCookieKey() throws Exception {
        String seed = "pcl-player-cookie-v1|" + System.getProperty("user.name", "")
                + "|" + System.getProperty("os.name", "") + "|" + System.getProperty("user.home", "");
        return java.security.MessageDigest.getInstance("SHA-256")
                .digest(seed.getBytes(StandardCharsets.UTF_8));
    }

    // ==================== 播放设置持久化 ====================
    private void loadSettings() {
        try {
            Path p = Paths.get(SETTINGS_FILE);
            if (!Files.exists(p)) return;
            Properties prop = new Properties();
            try (var in = Files.newInputStream(p)) { prop.load(in); }
            autoPlayOnStartup = Boolean.parseBoolean(prop.getProperty("autoPlayOnStartup", "false"));
            disclaimerShown = Boolean.parseBoolean(prop.getProperty("disclaimerShown", "false"));
            foliaFullscreenTipShown = Boolean.parseBoolean(prop.getProperty("foliaFullscreenTipShown", "false"));
            loopMode = prop.getProperty("loopMode", "列表循环");
            try { defaultVolume = Integer.parseInt(prop.getProperty("defaultVolume", "50")); }
            catch (NumberFormatException ignore) { defaultVolume = 50; }
            if (defaultVolume < 0) defaultVolume = 0;
            if (defaultVolume > 100) defaultVolume = 100;
            highAudioQuality = Boolean.parseBoolean(prop.getProperty("highAudioQuality", "true"));
            // 旧版本把该项存为"封面"/"歌词"（左侧封面区二选一），现已改为右侧"歌词/播放列表"。
            // 默认沿用"播放列表"：列表是可点选歌曲的主界面，歌词为可选视图。
            // 旧值"封面"以及其它非法值一律回落到"播放列表"，保证启动即可交互。
            playPageDisplay = prop.getProperty("playPageDisplay", "播放列表");
            if (!"歌词".equals(playPageDisplay) && !"播放列表".equals(playPageDisplay)) {
                playPageDisplay = "播放列表";
            }
            lastPlayedBvid = prop.getProperty("lastPlayedBvid", null);
            if (lastPlayedBvid != null && lastPlayedBvid.isBlank()) lastPlayedBvid = null;
            String dlDir = prop.getProperty("downloadDir", null);
            if (dlDir != null && !dlDir.isBlank()) downloadDir = new File(dlDir);
            String sepOutDir = prop.getProperty("separationOutDir", null);
            if (sepOutDir != null && !sepOutDir.isBlank()) separationOutDir = new File(sepOutDir);
            try { lastFolderId = Long.parseLong(prop.getProperty("lastFolderId", "0")); }
            catch (NumberFormatException ignore) { lastFolderId = 0; }
            lastFolderTitle = prop.getProperty("lastFolderTitle", null);
            if (lastFolderTitle != null && lastFolderTitle.isBlank()) lastFolderTitle = null;
            try { lastFolderCount = Integer.parseInt(prop.getProperty("lastFolderCount", "0")); }
            catch (NumberFormatException ignore) { lastFolderCount = 0; }
            lastFolderSeason = Boolean.parseBoolean(prop.getProperty("lastFolderSeason", "false"));
            try { lastFavTab = Integer.parseInt(prop.getProperty("lastFavTab", "0")); }
            catch (NumberFormatException ignore) { lastFavTab = 0; }
            if (lastFavTab != 0 && lastFavTab != 1 && lastFavTab != 3) lastFavTab = 0;   // 2=追番追剧不是收藏夹 tab

            // 歌词设置
            String srcLabel = prop.getProperty("lyricSourceOrder", null);
            if (srcLabel != null && LYRIC_SOURCE_ORDERS.containsKey(srcLabel)) {
                lyricSourceOrder = LYRIC_SOURCE_ORDERS.get(srcLabel);
            }
            try { lyricFontSize = Integer.parseInt(prop.getProperty("lyricFontSize", "16")); }
            catch (NumberFormatException ignore) { lyricFontSize = 16; }
            if (lyricFontSize < 12) lyricFontSize = 12;
            if (lyricFontSize > 36) lyricFontSize = 36;
            lyricFontCN = prop.getProperty("lyricFontCN", "Microsoft YaHei");
            lyricFontEN = prop.getProperty("lyricFontEN", "Computer Modern Italic");
            lyricFontCNPath = prop.getProperty("lyricFontCNPath", "");
            lyricFontENPath = prop.getProperty("lyricFontENPath", "");
            lyricBold = Boolean.parseBoolean(prop.getProperty("lyricBold", "true"));
            // 最近搜索关键词：一行一条（Properties 会自动转义换行）
            searchHistory.clear();
            String hist = prop.getProperty("searchHistory", "");
            if (!hist.isBlank()) {
                for (String s : hist.split("\\n")) {
                    String t = s.trim();
                    if (!t.isEmpty() && !searchHistory.contains(t)) searchHistory.add(t);
                }
                while (searchHistory.size() > 10) searchHistory.remove(searchHistory.size() - 1);
            }
            String colorLabel = prop.getProperty("lyricHighlight", "蓝色");
            if (LYRIC_COLORS.containsKey(colorLabel)) lyricHighlight = LYRIC_COLORS.get(colorLabel);
            useLyricRendererFX = Boolean.parseBoolean(prop.getProperty("useLyricRendererFX", "false"));
            // 应用主题：启动时只切色表+常量（此时 UI 尚未构建，构建时自然用新色），不重建界面
            String themeName = prop.getProperty("appTheme", "默认浅蓝");
            if (ALL_THEMES.containsKey(themeName) && !themeName.equals(currentThemeName)) {
                appTheme = themeName;
                currentThemeName = themeName;
                THEME = ALL_THEMES.get(themeName);
                applyThemeColors();
            }
            // 3D 配色方案：读回并校验在 JSON 配色表内，否则回退默认
            String scheme = prop.getProperty("d3ColorScheme", D3_COLOR_DEFAULT);
            d3ColorScheme = D3_COLOR_PRESETS.containsKey(scheme) ? scheme : D3_COLOR_DEFAULT;
            applyD3ColorScheme();   // 启动时把持久化的配色同步到 3D 渲染器
            try { d3ScreenIndex = Integer.parseInt(prop.getProperty("d3ScreenIndex", "0")); }
            catch (NumberFormatException ignore) { d3ScreenIndex = 0; }
            lyricAnchor = prop.getProperty("lyricAnchor", "左");
            if (!"左".equals(lyricAnchor) && !"中".equals(lyricAnchor) && !"右".equals(lyricAnchor)) {
                lyricAnchor = "左";
            }
            // 连续锚点优先；旧存档没有该项时按 左/中/右 推导
            d3AnchorX = loadDouble(prop, "d3AnchorX",
                    "右".equals(lyricAnchor) ? 0.78 : "中".equals(lyricAnchor) ? 0.5 : 0.18);
            d3AutoFlipRotate = Boolean.parseBoolean(prop.getProperty("d3AutoFlipRotate", "true"));
            d3RotateZ = loadDouble(prop, "d3RotateZ", 30);
            d3MinScale = loadDouble(prop, "d3MinScale", 0.7);
            d3MaxScaleBoost = loadDouble(prop, "d3MaxScaleBoost", 2.0);
            d3AffectRows = loadDouble(prop, "d3AffectRows", 8.0);
            d3TransRange = loadDouble(prop, "d3TransRange", 1.1);
            d3ZoomPower = loadDouble(prop, "d3ZoomPower", 3.0);
            d3ScaleBig = loadDouble(prop, "d3ScaleBig", 1.55);
            d3ScaleSmall = loadDouble(prop, "d3ScaleSmall", 0.75);
            d3StrokeWidth = loadDouble(prop, "d3StrokeWidth", 0.7);
            d3StrokeAuto = Boolean.parseBoolean(prop.getProperty("d3StrokeAuto", "false"));
            d3BlurEnabled = Boolean.parseBoolean(prop.getProperty("d3BlurEnabled", "true"));
            // 外观设置：读回并夹到滑块允许范围内
            windowOpacity = (int) loadDouble(prop, "windowOpacity", 100);
            if (windowOpacity < 50) windowOpacity = 50;
            if (windowOpacity > 100) windowOpacity = 100;
            windowCornerRadius = (int) loadDouble(prop, "windowCornerRadius", RADIUS);
            if (windowCornerRadius < 0) windowCornerRadius = 0;
            if (windowCornerRadius > 20) windowCornerRadius = 20;
            coverCornerRadius = (int) loadDouble(prop, "coverCornerRadius", COVER_RADIUS);
            if (coverCornerRadius < 0) coverCornerRadius = 0;
            if (coverCornerRadius > 30) coverCornerRadius = 30;
            titleBarOpacity = (int) loadDouble(prop, "titleBarOpacity", 85);
            if (titleBarOpacity < 30) titleBarOpacity = 30;
            if (titleBarOpacity > 100) titleBarOpacity = 100;
            frostGrain = (int) loadDouble(prop, "frostGrain", 14);
            if (frostGrain < 0) frostGrain = 0;
            if (frostGrain > 30) frostGrain = 30;
            bgBlueOpacity = (int) loadDouble(prop, "bgBlueOpacity", 100);
            if (bgBlueOpacity < 0) bgBlueOpacity = 0;
            if (bgBlueOpacity > 100) bgBlueOpacity = 100;
            bgBlueBlur = (int) loadDouble(prop, "bgBlueBlur", 14);
            if (bgBlueBlur < 0) bgBlueBlur = 0;
            if (bgBlueBlur > 30) bgBlueBlur = 30;
            whiteBgOpacity = (int) loadDouble(prop, "whiteBgOpacity", 100);
            if (whiteBgOpacity < 0) whiteBgOpacity = 0;
            if (whiteBgOpacity > 100) whiteBgOpacity = 100;
            cardBlurEnabled = Boolean.parseBoolean(prop.getProperty("cardBlurEnabled", "true"));
            // 自定义背景图片
            backgroundImagePath = prop.getProperty("backgroundImage", null);
            if (backgroundImagePath != null && backgroundImagePath.isBlank()) backgroundImagePath = null;
            bgImageOpacity = (int) loadDouble(prop, "bgImageOpacity", 100);
            if (bgImageOpacity < 0) bgImageOpacity = 0;
            if (bgImageOpacity > 100) bgImageOpacity = 100;
            bgImageBlur = (int) loadDouble(prop, "bgImageBlur", 0);
            if (bgImageBlur < 0) bgImageBlur = 0;
            if (bgImageBlur > 30) bgImageBlur = 30;
            // 全局快捷键绑定
            hotkeyManager.setBinding(HotkeyManager.PLAY_PAUSE, prop.getProperty("hotkey.PLAY_PAUSE", ""));
            hotkeyManager.setBinding(HotkeyManager.NEXT, prop.getProperty("hotkey.NEXT", ""));
            hotkeyManager.setBinding(HotkeyManager.PREV, prop.getProperty("hotkey.PREV", ""));
            hotkeyManager.setBinding(HotkeyManager.DESKTOP_LYRIC, prop.getProperty("hotkey.DESKTOP_LYRIC", ""));
            // 自定义歌名：键以 "customTitle." 前缀存放，键名做 URL 编码避免冒号/中文破坏 properties 解析
            for (String name : prop.stringPropertyNames()) {
                if (name.startsWith("customTitle.")) {
                    try {
                        String key = java.net.URLDecoder.decode(name.substring("customTitle.".length()), "UTF-8");
                        customTitles.put(key, prop.getProperty(name));
                    } catch (Exception ignore) {}
                }
            }
            System.out.println("[settings] 已恢复：自动播放=" + autoPlayOnStartup
                    + "，循环模式=" + loopMode + "，音量=" + defaultVolume);
        } catch (Exception e) {
            System.out.println("⚠ 读取设置失败: " + e.getMessage());
        }
    }

    // 从设置读取 double（解析失败回退默认值），避免区域小数点导致 NumberFormatException
    private double loadDouble(Properties prop, String key, double def) {
        try { return Double.parseDouble(prop.getProperty(key, fmtDouble(def))); }
        catch (NumberFormatException ignore) { return def; }
    }

    private void saveSettings() {
        try {
            Path p = Paths.get(SETTINGS_FILE);
            Files.createDirectories(p.getParent());
            Properties prop = new Properties();
            prop.setProperty("autoPlayOnStartup", String.valueOf(autoPlayOnStartup));
            prop.setProperty("disclaimerShown", String.valueOf(disclaimerShown));
            prop.setProperty("foliaFullscreenTipShown", String.valueOf(foliaFullscreenTipShown));
            prop.setProperty("loopMode", loopMode);
            prop.setProperty("defaultVolume", String.valueOf(defaultVolume));
            prop.setProperty("highAudioQuality", String.valueOf(highAudioQuality));
            prop.setProperty("playPageDisplay", playPageDisplay);
            // 工具箱里选过的下载目录 / 分离输出目录，下次进来要沿用
            if (downloadDir != null) prop.setProperty("downloadDir", downloadDir.getAbsolutePath());
            if (separationOutDir != null) prop.setProperty("separationOutDir", separationOutDir.getAbsolutePath());
            if (backgroundImagePath != null) prop.setProperty("backgroundImage", backgroundImagePath);
            prop.setProperty("bgImageOpacity", String.valueOf(bgImageOpacity));
            prop.setProperty("bgImageBlur", String.valueOf(bgImageBlur));
            if (lastPlayedBvid != null) prop.setProperty("lastPlayedBvid", lastPlayedBvid);
            prop.setProperty("lastFolderId", String.valueOf(lastFolderId));
            if (lastFolderTitle != null) prop.setProperty("lastFolderTitle", lastFolderTitle);
            prop.setProperty("lastFolderCount", String.valueOf(lastFolderCount));
            prop.setProperty("lastFolderSeason", String.valueOf(lastFolderSeason));
            prop.setProperty("lastFavTab", String.valueOf(lastFavTab));
            prop.setProperty("lyricSourceOrder", labelOfLyricSourceOrder(lyricSourceOrder));
            prop.setProperty("lyricFontSize", String.valueOf(lyricFontSize));
            prop.setProperty("lyricHighlight", labelOfLyricColor(lyricHighlight));
            prop.setProperty("lyricFontCN", lyricFontCN);
            prop.setProperty("lyricFontEN", lyricFontEN);
            prop.setProperty("lyricFontCNPath", lyricFontCNPath);
            prop.setProperty("lyricFontENPath", lyricFontENPath);
            prop.setProperty("lyricBold", String.valueOf(lyricBold));
            prop.setProperty("useLyricRendererFX", String.valueOf(useLyricRendererFX));
            prop.setProperty("d3ScreenIndex", String.valueOf(d3ScreenIndex));
            prop.setProperty("lyricAnchor", lyricAnchor);
            prop.setProperty("appTheme", appTheme);
            // 最近搜索关键词（一行一条）
            prop.setProperty("searchHistory", String.join("\n", searchHistory));
            prop.setProperty("d3ColorScheme", d3ColorScheme);
            prop.setProperty("d3AnchorX", fmtDouble(d3AnchorX));
            prop.setProperty("d3AutoFlipRotate", String.valueOf(d3AutoFlipRotate));
            prop.setProperty("d3RotateZ", fmtDouble(d3RotateZ));
            prop.setProperty("d3MinScale", fmtDouble(d3MinScale));
            prop.setProperty("d3StrokeWidth", fmtDouble(d3StrokeWidth));
            prop.setProperty("d3StrokeAuto", String.valueOf(d3StrokeAuto));
            prop.setProperty("d3BlurEnabled", String.valueOf(d3BlurEnabled));
            prop.setProperty("d3MaxScaleBoost", fmtDouble(d3MaxScaleBoost));
            prop.setProperty("d3AffectRows", fmtDouble(d3AffectRows));
            prop.setProperty("d3TransRange", fmtDouble(d3TransRange));
            prop.setProperty("d3ZoomPower", fmtDouble(d3ZoomPower));
            prop.setProperty("d3ScaleBig", fmtDouble(d3ScaleBig));
            prop.setProperty("d3ScaleSmall", fmtDouble(d3ScaleSmall));
            prop.setProperty("windowOpacity", String.valueOf(windowOpacity));
            prop.setProperty("windowCornerRadius", String.valueOf(windowCornerRadius));
            prop.setProperty("coverCornerRadius", String.valueOf(coverCornerRadius));
            prop.setProperty("titleBarOpacity", String.valueOf(titleBarOpacity));
            prop.setProperty("frostGrain", String.valueOf(frostGrain));
            prop.setProperty("bgBlueOpacity", String.valueOf(bgBlueOpacity));
            prop.setProperty("bgBlueBlur", String.valueOf(bgBlueBlur));
            prop.setProperty("whiteBgOpacity", String.valueOf(whiteBgOpacity));
            prop.setProperty("cardBlurEnabled", String.valueOf(cardBlurEnabled));
            prop.setProperty("hotkey.PLAY_PAUSE", hotkeyManager.getBinding(HotkeyManager.PLAY_PAUSE));
            prop.setProperty("hotkey.NEXT", hotkeyManager.getBinding(HotkeyManager.NEXT));
            prop.setProperty("hotkey.PREV", hotkeyManager.getBinding(HotkeyManager.PREV));
            prop.setProperty("hotkey.DESKTOP_LYRIC", hotkeyManager.getBinding(HotkeyManager.DESKTOP_LYRIC));
            // 自定义歌名：遍历 Map 写入，键名做 URL 编码
            for (var e : customTitles.entrySet()) {
                prop.setProperty("customTitle." + java.net.URLEncoder.encode(e.getKey(), "UTF-8"), e.getValue());
            }
            try (var out = Files.newOutputStream(p)) { prop.store(out, "pcl-player play settings"); }
        } catch (Exception e) {
            System.out.println("⚠ 保存设置失败: " + e.getMessage());
        }
    }

    /**
     * 记住当前播放的这首歌及其所属收藏夹（只存 BV 号与收藏夹标识，进度不保存）。
     * 下次启动时据此：1) 恢复这首歌；2) 自动加载该收藏夹以填充播放页列表、支持连播。
     */
    private void rememberPlayback(String bvid) {
        if (bvid == null) return;
        lastPlayedBvid = bvid;
        // 记录所属收藏夹：优先用当前选中的，其次在已缓存列表里反查这首歌属于哪个收藏夹
        FavFolder folder = lastSelectedFolder;
        if (folder == null) {
            for (var e : folderVideoCache.entrySet()) {
                if (e.getValue() == null) continue;
                for (FavVideo fv : e.getValue()) {
                    if (fv.bvid.equals(bvid)) { folder = e.getKey(); break; }
                }
                if (folder != null) break;
            }
        }
        if (folder != null) {
            lastFolderId = folder.id;
            lastFolderTitle = folder.title;
            lastFolderCount = folder.count;
            lastFolderSeason = folder.season;
        }
        saveSettings();
    }

    /**
     * 退出时记录"此刻歌单页选中的收藏夹"，下次启动自动加载并选中。
     * 与 rememberPlayback 的区别：那边记录的是"正在播放的歌所属收藏夹"（播放时触发），
     * 这里记录的是"当前选中的收藏夹"（退出时触发）。
     * 两者结合才能覆盖「退出前只是浏览了别的收藏夹、并没有播放其中歌曲」的情况。
     */
    private void savePlaylistStateOnExit() {
        // 关闭窗口会依次触发 setOnCloseRequest、setOnHiding，再加 JVM 停机钩子，
        // 最多调 3 次。只落盘一次，避免重复写文件和刷日志。
        if (exitStateSaved) return;
        exitStateSaved = true;
        try {
            FavFolder folder = lastSelectedFolder;
            if (folder != null) {
                lastFolderId = folder.id;
                lastFolderTitle = folder.title;
                lastFolderCount = folder.count;
                lastFolderSeason = folder.season;
                // 仅当用户确实进过歌单页、且停在收藏夹/本地歌单 tab（0/1/3）时才更新 tab；
                // 停在"追番追剧"(2) 或压根没进过歌单页时，保留上次记录的值
                if (favTabVisited && (currentFavTab == 0 || currentFavTab == 1 || currentFavTab == 3)) {
                    lastFavTab = currentFavTab;
                }
            }
            saveSettings();
            System.out.println("[exit] 已记录收藏夹: "
                    + (folder != null ? folder.title : "(无)") + " tab=" + lastFavTab);
            if (audioPlayer != null) audioPlayer.release();   // 清理预取缓存的临时文件
        } catch (Exception e) {
            // 退出阶段不可抛异常，否则会干扰关闭流程
            System.out.println("[exit] 记录收藏夹失败: " + e.getMessage());
        }
    }

    /** 初始化系统托盘。不支持时保持"关闭即退出"的原有行为 */
    private void setupSystemTray() {
        if (!java.awt.SystemTray.isSupported()) {
            trayAvailable = false;
            return;
        }
        try {
            systemTray = java.awt.SystemTray.getSystemTray();
            trayIcon = new java.awt.TrayIcon(makeTrayImage(), "plain bmusic player");
            trayIcon.setImageAutoSize(true);
            // 右键托盘图标弹出 JavaFX 菜单；左键作兜底。以"按下"为准，
            // 快速右击时松手才带 isPopupTrigger，若不防二次触发会"打开又被关掉"，
            // 反而只有长按才看得到菜单。
            trayIcon.addMouseListener(new java.awt.event.MouseAdapter() {
                @Override public void mousePressed(java.awt.event.MouseEvent e) {
                    if (e.getButton() == java.awt.event.MouseEvent.BUTTON3 || e.isPopupTrigger()) {
                        trayPressHandled = true;   // 标记已处理，松手不再触发
                        toggleTrayMenu();
                    }
                }
                @Override public void mouseReleased(java.awt.event.MouseEvent e) {
                    if (e.isPopupTrigger() && !trayPressHandled) toggleTrayMenu(); // 兜底：仅在松手派发时
                    trayPressHandled = false;
                }
            });
            // 双击/单击托盘图标：直接显示主窗口，不再弹菜单
            trayIcon.addActionListener(e -> showPrimaryWindow());
            systemTray.add(trayIcon);
            trayAvailable = true;
            System.out.println("[tray] 系统托盘已启用");
        } catch (Exception ex) {
            trayAvailable = false;
            System.out.println("[tray] 初始化失败，关闭将直接退出: " + ex.getMessage());
        }
    }

    /** 取当前光标的 AWT 屏幕坐标（失败返回 null 走兜底定位） */
    private java.awt.Point cursorPoint() {
        try {
            java.awt.PointerInfo pi = java.awt.MouseInfo.getPointerInfo();
            return pi != null ? pi.getLocation() : null;
        } catch (Exception ex) { return null; }
    }

    /** 右键切换菜单：已开则关，未开则在光标处弹出 */
    private void toggleTrayMenu() {
        java.awt.Point p = cursorPoint();
        Platform.runLater(() -> {
            if (trayMenuStage != null && trayMenuStage.isShowing()) { trayMenuStage.hide(); return; }
            showTrayMenu(p);
        });
    }

    /** 显示/置顶主窗口（双击托盘图标与菜单项共用） */
    private void showPrimaryWindow() {
        Platform.runLater(() -> {
            primaryStage.setIconified(false);
            primaryStage.show();
            primaryStage.toFront();
            if (lyricSettingsStage != null && lyricSettingsStage.isShowing()) lyricSettingsStage.toFront();
        });
    }

    /** 点击托盘图标时弹出 JavaFX 小菜单；p 为 AWT 屏幕坐标（右键位置），null 则用屏幕右下角兜底 */
    private void showTrayMenu(java.awt.Point awtPt) {
        if (trayMenuStage == null) buildTrayMenu();
        if (trayMenuStage.isShowing()) return;   // 幂等：已显示则不再定位
        // AWT 屏幕坐标 -> JavaFX 逻辑坐标（规避 DPI 缩放导致的错位）
        javafx.stage.Screen target = javafx.stage.Screen.getPrimary();
        double fxX, fxY;
        if (awtPt != null) {
            java.awt.Dimension awtSize = java.awt.Toolkit.getDefaultToolkit().getScreenSize();
            javafx.geometry.Rectangle2D pb = target.getVisualBounds();
            double sx = pb.getWidth() / awtSize.getWidth();
            double sy = pb.getHeight() / awtSize.getHeight();
            fxX = awtPt.x * sx;
            fxY = awtPt.y * sy;
            for (javafx.stage.Screen s : javafx.stage.Screen.getScreens()) {
                if (s.getVisualBounds().contains(fxX, fxY)) { target = s; break; }
            }
        } else {
            javafx.geometry.Rectangle2D pb = target.getVisualBounds();
            fxX = pb.getMaxX() - 160;
            fxY = pb.getMaxY() - 80;
        }
        final double px = fxX, py = fxY;
        // 先以透明显示拿到真实尺寸，再定位，避免未布局时宽高为 0 跑到屏幕外
        trayMenuStage.setOpacity(0);
        trayMenuStage.show();
        double w = trayMenuStage.getWidth();
        double h = trayMenuStage.getHeight();
        // 水平仍从指针向右展开；垂直以指针为中心（指针位于菜单左侧垂直正中）
        double x = px;
        double y = py - h * 0.5;
        javafx.geometry.Rectangle2D b = target.getVisualBounds();
        x = Math.max(b.getMinX(), Math.min(x, b.getMaxX() - w));
        y = Math.max(b.getMinY(), Math.min(y, b.getMaxY() - h));
        trayMenuStage.setX(x);
        trayMenuStage.setY(y);
        trayMenuStage.setOpacity(1);
        trayMenuStage.toFront();
    }

    /** 无坐标时的兜底入口（左键） */
    private void showTrayMenu() {
        showTrayMenu(null);
    }

    /** 构建托盘菜单（无装饰小窗，含"显示主窗口 / 退出"） */
    private void buildTrayMenu() {
        trayMenuStage = new Stage();
        trayMenuStage.initStyle(javafx.stage.StageStyle.UNDECORATED);
        trayMenuStage.setAlwaysOnTop(true);
        javafx.scene.layout.VBox box = new javafx.scene.layout.VBox();
        box.setStyle("-fx-background-color:" + theme("panel") + ";-fx-border-color:" + theme("trayBorder") + ";-fx-border-width:1;-fx-padding:1;");
        javafx.scene.control.Button showBtn = new javafx.scene.control.Button("显示主窗口");
        javafx.scene.control.Button exitBtn = new javafx.scene.control.Button("退出");
        for (javafx.scene.control.Button b : new javafx.scene.control.Button[]{showBtn, exitBtn}) {
            b.setPrefWidth(92);
            b.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            b.setStyle("-fx-background-color:" + theme("panel") + ";-fx-text-fill:" + theme("trayText") + ";"
                    + "-fx-font-size:11px;-fx-padding:4 6;-fx-cursor:hand;");
            b.setOnMouseEntered(e -> b.setStyle("-fx-background-color:" + theme("trayHoverBg") + ";-fx-text-fill:" + theme("trayHoverText") + ";"
                    + "-fx-font-size:11px;-fx-padding:4 6;-fx-cursor:hand;"));
            b.setOnMouseExited(e -> b.setStyle("-fx-background-color:" + theme("panel") + ";-fx-text-fill:" + theme("trayText") + ";"
                    + "-fx-font-size:11px;-fx-padding:4 6;-fx-cursor:hand;"));
        }
        showBtn.setOnAction(e -> {
            trayMenuStage.hide();
            showPrimaryWindow();
        });
        exitBtn.setOnAction(e -> {
            trayMenuStage.hide();
            trayExit();
        });
        box.getChildren().addAll(showBtn, exitBtn);
        javafx.scene.Scene sc = new javafx.scene.Scene(box);
        sc.setFill(javafx.scene.paint.Color.TRANSPARENT);
        trayMenuStage.setScene(sc);
        trayMenuStage.sizeToScene();
        // 点击别处自动关闭菜单
        trayMenuStage.focusedProperty().addListener((o, ov, nv) -> {
            if (!nv) trayMenuStage.hide();
        });
    }

    /** 生成简单的蓝色托盘图标（不依赖外部图片资源） */
    private java.awt.Image makeTrayImage() {
        // 优先用打包进 classpath 的 app_icon.png（用户放的真实图标）
        try (java.io.InputStream is = getClass().getResourceAsStream("/app_icon.png")) {
            if (is != null) {
                java.awt.image.BufferedImage full = javax.imageio.ImageIO.read(is);
                if (full != null) {
                    // 缩放到 16x16（托盘图标要求小尺寸）
                    java.awt.image.BufferedImage scaled =
                            new java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D g = scaled.createGraphics();
                    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                            java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                            java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
                    g.drawImage(full, 0, 0, 16, 16, null);
                    g.dispose();
                    return scaled;
                }
            }
        } catch (Exception ignored) { }
        // 兜底：画一个蓝底白 "L" 的圆形
        int s = 16;
        java.awt.image.BufferedImage img =
                new java.awt.image.BufferedImage(s, s, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = img.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING,
                java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new java.awt.Color(Integer.parseInt(theme("primary").substring(1), 16)));
        g.fillOval(1, 1, s - 2, s - 2);
        g.setColor(java.awt.Color.WHITE);
        g.setFont(new java.awt.Font("SansSerif", java.awt.Font.BOLD, 12));
        java.awt.FontMetrics fm = g.getFontMetrics();
        String t = "L";
        g.drawString(t, (s - fm.stringWidth(t)) / 2, (s + fm.getAscent()) / 2 - 1);
        g.dispose();
        return img;
    }

    /** 最小化到托盘：隐藏主窗口及其附属的设置窗口 */
    private void hideToTray() {
        if (lyricSettingsStage != null && lyricSettingsStage.isShowing()) lyricSettingsStage.hide();
        primaryStage.hide();
    }

    /** 托盘菜单"退出"：移除图标并真正退出 JVM */
    private void trayExit() {
        trayExit = true;
        if (systemTray != null && trayIcon != null) {
            systemTray.remove(trayIcon);
            trayIcon = null;
        }
        Platform.runLater(() -> {
            primaryStage.close();
            Platform.exit();
        });
        // AWT 托盘线程可能阻止 JVM 退出，强制结束兜底
        new Thread(() -> {
            try { Thread.sleep(400); } catch (InterruptedException ignored) {}
            System.exit(0);
        }).start();
    }

    public static void main(String[] args) {
        // 单实例守卫：已在运行时提示后退出，避免多开抢同一个端口/托盘/音频设备
        if (!acquireSingleInstance()) {
            notifyAlreadyRunning();
            return;
        }
        launch(args);
    }

    /**
     * 单实例守卫：同一时间只允许一个实例运行。
     * <p>用文件锁实现——锁随进程退出由系统自动释放，不会残留死锁。
     * 锁文件放在 {@code user.home} 而非当前工作目录，这样从 IDEA 启动的
     * 开发版和打包后的 {@code PCPlayerUI.exe} 也会互斥，不能各开一份。
     *
     * @return true=抢到锁，本进程是首个实例；false=已有实例正在运行
     */
    private static boolean acquireSingleInstance() {
        try {
            Path dir = Paths.get(System.getProperty("user.home"), ".pcl-player");
            Files.createDirectories(dir);
            instanceChannel = FileChannel.open(dir.resolve("run.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            instanceLock = instanceChannel.tryLock();
            if (instanceLock == null) {
                // 锁被占 = 已有实例
                instanceChannel.close();
                instanceChannel = null;
                return false;
            }
            return true;
        } catch (Exception e) {
            // 拿不到锁就放行：守卫失败绝不能连正常启动都一起拦住
            System.out.println("[single] 单实例检查跳过: " + e.getMessage());
            instanceChannel = null;
            instanceLock = null;
            return true;
        }
    }

    /**
     * 启动本地回环端口监听：第二个实例连上来即调用已有实例把窗口显示/置顶。
     * 守护线程运行，绑定失败（端口被占）仅打印警告，不影响正常启动。
     */
    private static void startIpcServer() {
        try {
            ipcServer = new java.net.ServerSocket(IPC_PORT, 0, java.net.InetAddress.getByName("127.0.0.1"));
            Thread t = new Thread(() -> {
                while (ipcServer != null && !ipcServer.isClosed()) {
                    try (java.net.Socket s = ipcServer.accept()) {
                        try { s.getOutputStream().write(1); } catch (Exception ignored) {}
                        if (appInstance != null) appInstance.showPrimaryWindow();  // 复用托盘"显示窗口"
                    } catch (java.io.IOException ignored) { }
                }
            }, "ipc-show-window");
            t.setDaemon(true);
            t.start();
        } catch (java.io.IOException e) {
            System.out.println("[ipc] 显示服务启动失败(端口可能已被占用): " + e.getMessage());
        }
    }

    /**
     * 已有实例在运行：连本地回环端口通知老实例把窗口显示/置顶，然后本进程退出。
     * 不再弹窗/不再静默——直接激活已经运行的程序窗口（用户再双击一次 = 把已开的程序提到前台）。
     */
    private static void notifyAlreadyRunning() {
        System.out.println("[single] 程序已在运行，激活已有窗口");
        try (java.net.Socket s = new java.net.Socket(java.net.InetAddress.getByName("127.0.0.1"), IPC_PORT)) {
            s.getOutputStream().write(1);
            s.setSoTimeout(2000);
            try { s.getInputStream().read(); } catch (Exception ignored) {}
        } catch (Throwable ignored) {
            // 连不上（老实例无此能力/端口被占）就直接退出
        } finally {
            System.exit(0);   // 本进程不留下，干净退出
        }
    }
}
