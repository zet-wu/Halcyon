# 歌词播放与绘制

## 时间来源

- **音频探针**：`EllaRenderersFactory` 为每个播放器创建独立的 `AudioClockProbe`。`ClockAudioSink` 包装 AudioTrack 与 Oboe，记录有效音频位置读取的单调时刻、序号和刷新代数，不把音频输出位置当作歌曲位置。预播播放器的探针与主播放器相互隔离。
- **服务时钟发布**：`ServicePlaybackClock` 在播放器 application looper 上读取媒体位置，前后核对探针序号（最多重读两次）。位置或状态变化时更新锚点，并通过 `LyricClockBus` 将快照推送给同进程消费者（播放页、桌面歌词与服务内消费者）；状态变化主动发布，播放中按需采样，无消费者时不保留采样定时器。
- **客户端时钟外推**：`PlaybackClockSnapshot` 区分播放实例、连续播放段和跳转请求。`PlaybackClock` 按单调时间与倍速线性外推，连续播放时的追平速率上限为播放倍速的 10%，单次外推上限 350 ms；暂停、缓冲与过期采样停止外推，跳转与循环通过播放段切换定位。
- **跳转与起步门**：应用内跳转命令携带播放实例、请求序号与目标位置，服务校验调用方并去重。`ServicePlaybackClock.seek()` 记录发令前探针代数并屏蔽同步回调，返回后递增播放段、初始化起步门并发布带 `seekRequestId` 的新段快照；客户端收到同实例且 `seekRequestId >= waiting.requestId` 的快照即结束 `SeekPreview`，命令拒绝、发送失败或断连则通过 `cancelSeekPreview` 回退到实际位置。外部跳转共用 `resetSegment` 起步门。
  - 本地有探针路径以 `(gateGeneration, held)` 控制外推起步：音频输出刷新时以新一代首个可信位置更新参照（未推进前显示仍保持 `held`），播放中观测到同代可信位置严格前进后放开 `canExtrapolate`。本地持续播放且非缓冲超过 1000 ms 仍无有效探针采样时，直接发布 `player.currentPosition` 且 `canExtrapolate = false`，探针恢复后回到正常配对。
  - 远端无探针路径（如 Cast）标记 `directFollow = true` 与 `canExtrapolate = false`，`PlaybackClock` 直接跟随 Media3 公开位置，不叠加本地外推与同段单调下限。本地与远端切换时更换播放实例。
- **Oboe 倍速与位置检查点**：`OboeAudioSink` 通过 `SonicStageAudioProcessor` 包装 Media3 `SonicAudioProcessor`：`1.0x` 原速（`speed == 1f && pitch == 1f`）完全绕过 Sonic，保持零拷贝直通；变速或变调（含 USB 独占模式）时启用 Sonic，其中 8/24/32-bit 整数 PCM 经 `PreSonicFloatAudioProcessor` 转为 `PCM_FLOAT` 送入 Sonic，再由 `PostSonicFormatAudioProcessor` 恢复目标输出编码。播放中变更参数时，待当前在途输入与待写输出排空后在下一新缓冲区边界刷新参数，并将 `(playbackParameters, mediaTimeUs, framesSubmitted)` 记入 `MediaPositionCheckpoint` 队列，仅输出编码变化时才重开硬件流。`getCurrentPositionUs` 按 `framesRead()` 推进检查点并按当前段倍速换算媒体时间，`getPlaybackParameters()` 仍回报请求参数，`ClockAudioSink` 通过 `AudioClockProbe` 将当前播音段倍速 `activePlayoutSpeed()` 透传给 `ServicePlaybackClock`。

## 歌词版本与来源

- **源文档与边界校验**：源文档由读取、编辑和导出层维护。`TextUnit`、人声与副轨的词级计时同时识别起点和终点（`startMs != null || endMs != null`）；仅 TTML 根元素显式声明 `itunes:timing="Line"` 时强制逐行，单行内单个带时间 `<span>` 视为单定时词。`expandedTimingBounds` 只向外扩展已有父端点（Ruby 归正文词，定时副轨归所属人声，伴唱与主唱的来源关联不产生时间包含），全曲 TTML 容器单独遍历全部人声计算范围。
- **单通道人声投影**：`projectDocumentToVocals` 将 `LyricDocument` 直接投影为独立的单人声 `LyricLine` 列表与 `LyricGroup` 关系表，保留 `id`、`groupId`、`role`（`PRIMARY` / `BACKGROUND` / `OPENING_METADATA`）、歌手信息、`parts`（严格覆盖 `[0, text.length)` 的 `TimedTextPart` 切片）、`pronunciationTrack` / `translationTrack` 以及原始可空端点（`sourceStartMs` / `sourceEndMs` 不回填估算值）。`LyricLine` 的 `hasAuthoredBodyTiming`、`hasTimedBodyParts` 与 `hasExplicitRuby` 均由 `parts` 只读派生。
  - TTML 读取保留 `x-bg` 自身显式 `begin`/`end`：纯伴唱段缺失端点优先继承 `<p>` 起止再回退子词；含主唱段保持只用 `x-bg` 自身或子词时间。缺时过滤按单条人声执行，混合段中缺起点的主唱被跳过时，有时间的 `x-bg` 仍按自身时间播放；既无自身起点也无子项起点的混合段伴唱保持 `sourceStartMs = null`，播放估时回退段起点。
  - 行级有效结束时间由 `VocalLineProjection.withVocalPlaybackIntervals` 统一推导：优先使用覆盖已知真实端点的显式行尾；否则若末个可唱词有真实结束时间则取全部真实子端点最大值；否则主唱回退下一更晚主唱起点或歌曲时长（未知时长暂用 4000 ms），伴唱回退所属主唱有效结束时间、下一更晚人声起点或歌曲时长。
  - 确定行尾后，`InternalTimingAllocator` 先用完整 Ruby 的最早起点和最晚终点补齐缺失的正文边界。部分缺时的 Ruby 只有首音起点、末音终点可靠时才能分别固定对应边界，其余已知时间约束相邻词的分界。显式逐行模式不推导词界。正文和 Ruby 保留来源端点标记，重算时忽略先前估时。
  - 在同一父级、同一轨道内分配剩余显示时间。整组无可用边界时保持 `null`；连续缺时按可见字素数（正文/副轨）或音节数（Ruby）累计取整平分；纯空白和独立标点不独占时长；零时长（`startMs == endMs`）保持为固定边界；两侧重叠无合法空档时缺时部分保持静态。
  - 文件偏移在基础投影应用；手机用户偏移、黑名单、隐藏额外信息与片头卡片在 `preparePlaybackLyrics` 应用。
- **加载与接管**。控制器和服务向 `PlaybackLyricCoordinator` 提供播放快照。服务首次拿到有效歌曲后，以实际发声的实例、歌曲和曲长为准。服务退出时恢复控制器快照。协调器独立持有会话任务，最后一个使用方退出才释放。相同来源和设置下，切换实例只重新绑定发布目标，正在读取的任务、已确认的空结果、歌词和格式探测都能继续使用。读取失败或远程元数据未就绪时允许接管方重试。
- **编辑与刷新**。本地文件用路径关联编辑、刷新和格式选择。协调器随歌词发布当前文件版本的偏移设置键，界面读写和歌词投影共用这个键。编辑后的快照可以先于 MediaItem 更新，只在对应文件仍在播放时使用。修改时间、大小、在线歌词或选源配置变化会更换读取批次。片头字段和有效曲长只影响投影。每首歌独立保存待刷新版本，成功发布后只确认本次处理的版本，取消、失败和其他曲目的刷新不会吞掉请求。切歌无需等待阻塞中的读取结束，过期批次不能覆盖新结果。
- **内容与格式**。`PlaybackLyricStore.state` 发布歌词内容，`formatState` 单独发布格式菜单。来源模式和单曲格式选择由 `selection` 统一管理。界面按歌曲和批次匹配。每次投影发布成功后，协调器使用 `publish` 返回的版本提交下一次投影。普通切歌先发布歌词，再探测本地双格式。外置文件可以独立于音频变化，同一首本地歌曲切换来源时会重读正文并重新探测格式。远程歌曲切换来源时沿用有效的格式结果，打开菜单时按需探测，显式刷新时补查。有单曲覆盖时先重新检查，确认只剩一种格式就删除该选择并按默认来源加载。探测异常不会中断歌词播放。首次发布达到 400 ms 时，`PlayerLyrics` 记录读取、前置探测、投影和总耗时。
- **投影**。偏移、黑名单、片头、行尾策略和有效曲长变化只重算显示内容。协调器在后台保留最近三次非空来源的投影。仅当读取返回同一对象且歌曲、当前偏移、过滤设置、片头、行尾和曲长都相同时复用。重新读取生成新对象后自动失效。
- **播放页**。歌词等待期间保留迷你歌词区占位，独立歌词页等待控制器与服务曲目匹配时留空（超过 700 ms 兜底显示进度），当前批次连续加载 260 ms 后显示进度。封面展示共用一帧解码画面。加载下一首时保留上一帧和配色，当前曲目的原图预览与分享只使用当前资源。确认无图或解码失败后显示默认封面。
- **外部适配**。外部重发只消费当前歌曲已发布的内容。实时通知和小米超级岛只接收匹配当前歌曲的封面，图片就绪后按请求版本更新。通知、小组件、厂商桥接与 Web v1 通过 `ExternalLyricProjection` 单向适配，并与海报词/字形共用 `extractCompleteTimedPartsOrEmpty` 完整性守门，遇到非空白静态夹缝统一退回整行输出。

## 人声和窗口

- `LyricTimeline` 将演唱、提前入场（默认 400 ms）与行尾保亮（由可插拔 `LineHoldPolicy` 控制）编成左闭右开事件表，同刻先结束再开始。默认实现 `DefaultCrossGroupHoldPolicy` 通过 `resolveLineHoldPolicy` 由用户偏好 `lyricLineEndHoldMs`（默认 `800 ms`，`0` 为关闭，支持 `100..3000 ms` 步进或 `-1` 表示直到下一行开始）与真实长间奏列表构造，保亮窗口在跨组下一行视觉起点或下一真实间奏起点处截断；`LyricTimelines` 缓存按行列表身份、提前量及策略值语义索引。所有原生与外部歌词出口（含主歌词页、封面迷你歌词、海报场景、`PlaybackLyricsDisplayPipeline`、`LyricIndexPolicy` 与 Web v2）共享同一保亮策略。绝对位置查询通过二分返回演唱集合、视觉集合、保亮集合、内容焦点和间奏状态；焦点优先级为主唱优先、同角色取最近起唱、同刻取稳定顺序靠后者，空档保持最后实际焦点。
- `LyricDisplayResolver` 复用按歌词版本预计算的 `LyricDisplayIndex`（片头索引、纯文本回退焦点、单伴唱配对与组展开区间、间奏二分表）以常数时间查表与二分解析每帧状态；行与行之间按实际起点排序，单伴唱早于主唱时紧贴置于主唱之前，同刻或晚于主唱时紧贴置于主唱之后。`AppleMusicLyricsView` 仅对 `EXPANDABLE_SINGLE` 伴唱行挂载展开动画，展开区间覆盖整组 `[最早入场, 最晚结束)` 避免组内空档闪折，并将行位移弹簧挂在折叠裁剪外层，避免滚动时被静止裁剪框水平截断。
- 滚动目标按行高与重叠分层处理：当较早组的后置伴唱仍在演唱且与下一主唱重叠时，保持滚动焦点在未唱完的伴唱行上，唱完后再滚向下一主唱；普通高度行始终按用户设定的焦点位置（`focusOffsetRatio`）与行内锚点（`blockAlign`）滚动对齐，仅单条焦点行高度严格超过视口时按包含上置独立音译的实际偏移跟踪当前视觉行。间奏按真实人声时间并集计算。底部迷你播放条的主行与副行独立建 key，主行未变而仅副行在翻译与伴唱间切换时主行保持静止、副行轻柔淡入淡出。

## 排版与扫光

- **样式收集**：各窗口顶层通过 `AppleMusicLyricsViewPreferences`、`rememberLyricVisualStylePreferences()` 与 `resolvePlayerLyricLayoutProfile` 统一收集样式偏好并构造不可变 `LyricRenderStyle` 向下透传，保留桌面显式 `unsungAlpha` 与海报 `LocalKaraokeRainbowOverride(false)`。语言覆盖上下文仅覆写 locale 字段，确保窗口尺寸、密度与字号倍率变更即时生效。
- **窗口渲染准备**：所有原生渲染入口（主歌词页、封面、迷你歌词、经典桌面、横屏时钟、流岚与状态栏精简单/双行）统一在组合缓存中调用 `prepareVocalForRender(line, VocalRenderConfig)` 生成只读 `PreparedVocalRenderModel`，保持原 `LyricLine` 与正文文字只读不变：
  - 正文含任意来源端点或已分配时间时，原样保留各 `Timed`（含零时长）与 `Static` 切片；整组无词时间且开启“逐行歌词逐字化”时，含显式 Ruby 的行保留原切片结构分配模拟时间，纯行时间歌词由 `splitFauxWordRanges` 切出严格覆盖 `[0, text.length)` 的连续区间。
  - 每词的 Ruby 组有任意端点时保留真实/已分配时间，整组无时间时跟随逐字化开关决定静态或均分；开启贴字音译时，由 `PronunciationAlignment` 对需要注音的正文或假名音译逐人声匹配。正时长音节必须与正文实际重叠，依次优先双端相等、完整包含、词后留白和 25 ms 容差。并列时比较重叠时长、端点误差和原文顺序。允许一词多音，零时长括号跟随相邻音节。归属唯一且整组首尾通过校验才贴字，否则退回 `SeparateRow`（无逐词时间且开启逐字化时通过 `bodySungFractionAt` 跟随正文进度）。
- **断行、双向排版与单次绘制**：`LyricLayoutEngine.layoutVocal` 与 `buildSweepPlan` 直接消费 `PreparedVocalRenderModel`：
  - 正文分词、字符范围和点击时间保留原始归属。布局在去掉行末换行符前记录强制断点。候选行和最终绘制按同一规则计算可见宽度，自动折行去掉边缘水平空白，保留行内空格和注音占宽。长行贪心路径和末两行再平衡也使用相同宽度。
  - 断行器 `balancedLyricRows`（静态多行与逐字路径共用）优先最小行数与防孤字，随后对标点（句读及括号边界）与空格给予明确权重；无标点/空格约束时对前行赋予略高于末行的紧凑权重，使前行视觉略长于后行而非机械等分。多行模式下的超宽单元按字素簇内部拆分（英文短语优先空格，并为紧邻末尾标点预留宽度），整体注音按累计比例分配并保留各音节真实时间与来源词点击。
  - 双向混排由 `LyricBidi` 按 Unicode UAX #9（`java.text.Bidi` P2/P3）确定段落方向与字符级层级，跨层级切片拆成单向子片并锁定单向 `TextDirection` 测量，逻辑断行后按排执行 L1/L2 视觉重排，同时统一静态/逐字物理对齐与单行 `LyricWordFocusScroll` 的 RTL 镜像滚动。
  - `VocalPlanCanvas` 在单次绘制中完成正文、显式 Ruby、贴字音译、逐字抬升、长音发光/波浪、羽化、描边与彩虹/HDR 高亮。彩虹高亮同步作用于正文、显式 Ruby、贴字音译及独立成行的 `TimedReadingText`；含定时 Ruby 的多音节词按单个音节时长判定长音，仅在唱到达标音节区间时同时点亮对应 Ruby 音节与所属正文词。整行点击、双击、长按和波纹由 `AppleMusicLyricLine` 统一处理，逐词点击将坐标换算到画布局部坐标查询 `wordTargets`，未命中或未开启时回退整行点击。
- **海报歌词模块（`ui/poster/lyric/`）**：与海报墙画廊（`PosterWall*.kt`）解耦，按 `core/`、`hud/`、`scenes/` 与薄入口壳分层组织：
  - **状态与阅读推进（`lyric/core/`）**：`PosterLyricController` 统一构建时间轴、单轨道主唱推进表（`PosterSingleTrackTimeline`，按主唱起唱顺序单调推进）、纯主唱队列（`PosterTrackQueue`，全曲无主唱时回退全部行）以及主行、顶部副行、行亮度和底部伴随行可见度，并隔离环境时钟（暂停即冻结）与同步时钟。`PosterReadingTimeline` 将同 `startMs` 连续词归一为只读阅读推进区间，供运镜、拼贴分镜与流岚长句纵滚共享。`PosterWordBlock` 单向消费 `prepareVocalForRender`，支持 `FLOW` / `COLLAGE` 词块测量、LRU 缓存与多轨羽化扫光。`PosterCollageEngine` 区分定时锚点、同刻成员与无时间词段排期，与 `SonnetBackdropCache` 一起在组合期预计算。`PosterViewportCamera` 负责水平运镜与柔和边缘羽化。
  - **屏幕层 HUD（`lyric/hud/`）**：`PosterScreenHud` 独立于场景相机，统一绘制顶部副行（`PosterTopOverlapHud`，展示叠唱旧主唱或伴唱，叠唱主唱优先）以及底部独立音译与译文（`PosterBottomCompanionHud` 与时计专用居中折行 HUD）。
  - **六套场景与桌面浮层（`lyric/scenes/` + 薄入口）**：`OrbitLyricScene` 沿 `-24°` 倾斜椭圆轨道随句内进度连续推进并支持长句水平运镜；`ClockLyricScene` 拆分表盘世界层（居中构图、长句推轨、间奏回中、星空视差）与屏幕层副行 HUD；`ColorFieldLyricScene`、`GlowLyricScene`、`SonnetLyricScene` 通过 `PosterSurfaceMode` 共用全屏与桌面浮层绘制代码，桌面浮层（`PosterLyricOverlayStyle` + `DesktopComposeLyricView`）通过 `PosterOutlineMode` 按实际字色解析描边；`FlowLyricScene` 复用多行焦点与阅读推进，按视口比例和单次 `fontScale` 计算主行、邻行与伴唱字号，并将行高变化接入滚动位置更新。
- **绘制期读时与指标**：播放进度在绘制阶段读取，仅字号或宽度变化时重新测量。Debug 构建的 `LyricClock` 日志对照服务与控制器时间，`LyricRenderMetrics` 记录测量、轨迹、重组、帧间隔与快照发布次数。

## Web

`/api/lyrics/{id}` 保留 v1（向后兼容单伴唱折叠与独立伴唱字段），`?v=2` 返回版本化独立人声（包含文件偏移，排除手机用户偏移与片头模板，并在行级与词级保留可空 `sourceStartMs` / `sourceEndMs`、`inferredEnd` 及可选 `holdMs` 字段）。浏览器直接读取 `audio.currentTime`。时间轴事件、间奏和行尾保持共用有效整行区间，排除空白、缺时和结束时间不晚于开始时间的行。逐字零时长仍在对应时刻直接点亮。默认策略倒序预计算下一组入场时间，同刻入场的声部互不截断。`lyric-timeline.mjs` 与 Kotlin 共享相同的 `holdPolicy` 接口（支持 `0`、定长、`< 0` 直到下一行开始及真实间奏起点截断），并通过 `ActiveVocalSweepScheduler` 仅驱动当前活动人声的扫光更新；本地 CSS 与 ES module 不依赖外部 CDN。
