export type SupportedLocale = "en" | "ar" | "es" | "ja";

export interface WebStrings {
  locale: SupportedLocale;
  dir: "ltr" | "rtl";
  brandSubPrefix: string;
  androidApk: string;
  disconnect: string;
  notConnected: string;
  heroEyebrow: string;
  heroTitle: string;
  heroLead: string;
  tabFlasher: string;
  tabExplorer: string;
  explorerTitle: string;
  explorerSearchPlaceholder: string;
  explorerFilterOem: string;
  explorerAllOems: string;
  explorerAllOses: string;
  explorerLoading: string;
  explorerOfflineError: string;
  retryLoadingCatalog: string;
  retry: string;
  stepConnect: string;
  stepChooseOs: string;
  stepRecovery: string;
  stepSideload: string;
  step1Heading: string;
  step1Lead: string;
  quickStartTitle: string;
  quickStart1: string;
  quickStart2: string;
  quickStart3: string;
  riskWarningTitle: string;
  riskWarningBody: string;
  connectPhoneUsb: string;
  connecting: string;
  demoPixel8: string;
  demoSamsung: string;
  step2Heading: string;
  step2SearchPlaceholder: string;
  browseOses: string;
  changePhone: string;
  browsingPreview: string;
  step2OfflineError: string;
  step3Heading: string;
  step3ConnectRequired: string;
  step3GoToStep1: string;
  step3TryDemo: string;
  selectOsInStep2: string;
  aboutSummary: string;
  advancedSummary: string;
  cancel: string;
  eraseAndInstallBtn: string;
}

const EN: WebStrings = {
  locale: "en",
  dir: "ltr",
  brandSubPrefix: "Browser WebUSB & Phone-to-Phone OTG",
  androidApk: "Android APK",
  disconnect: "Disconnect",
  notConnected: "Not Connected",
  heroEyebrow: "HARDWARE PROTOCOL WORKBENCH · WEBUSB + OPFS ZERO-RAM",
  heroTitle: "Direct USB Android OS installation from the browser.",
  heroLead:
    "Detects Samsung Odin/LOKE, multi-partition Sparse Fastboot, and Recovery ADB Sideload with SHA-256 pre-flight verification.",
  tabFlasher: "USB Flasher Wizard",
  tabExplorer: "Instant Device Explorer",
  explorerTitle: "Universal Android Device Explorer",
  explorerSearchPlaceholder: "Search brand, model, or codename (Pixel 8, S10+, Nothing)",
  explorerFilterOem: "Filter by OEM",
  explorerAllOems: "All OEMs",
  explorerAllOses: "All OSes",
  explorerLoading: "Loading Sharded Edge Catalog (638+ Android models across 56 OEMs)...",
  explorerOfflineError:
    "Unable to load the Device Catalog — you appear to be offline or the network request failed. Check your internet connection and retry.",
  retryLoadingCatalog: "Retry Loading Catalog",
  retry: "Retry",
  stepConnect: "Connect",
  stepChooseOs: "Choose OS",
  stepRecovery: "Recovery",
  stepSideload: "Sideload",
  step1Heading: "Connect Your Phone",
  step1Lead:
    "Plug in any Samsung Galaxy, Google Pixel, Fairphone, Nothing, OnePlus, Motorola, Xiaomi, or Sony phone over USB to detect hardware, bootloader lock status, and compatible OS releases.",
  quickStartTitle: "First-Time Quick Start (1 min):",
  quickStart1: "1. Back up important photos & files from the phone you want to flash.",
  quickStart2:
    "2. On the target phone: Settings → About phone → tap Build number 7× → Developer options → enable OEM unlocking & USB debugging.",
  quickStart3: "3. Connect via USB and click Connect Phone (USB) below.",
  riskWarningTitle: "Use carefully at your own risk:",
  riskWarningBody:
    "Unlocking bootloaders and flashing custom OSes permanently erases all data on the target phone. Provided AS-IS with no warranty.",
  connectPhoneUsb: "Connect Phone (USB)",
  connecting: "Connecting...",
  demoPixel8: "Demo: Google Pixel 8",
  demoSamsung: "Demo: Samsung Galaxy",
  step2Heading: "Choose Operating System",
  step2SearchPlaceholder: "Search any phone (Pixel 8, Nothing, S10+, Redmi, Realme, Infinix, Motorola...)",
  browseOses: "Browse OSes",
  changePhone: "Change Phone",
  browsingPreview: "Browsing Preview",
  step2OfflineError:
    "Network error while loading OS builds — you appear to be offline or unreachable. Check your internet connection and tap Retry.",
  step3Heading: "Install Custom Recovery",
  step3ConnectRequired:
    "Connect your phone via USB in Step 1 to enable flashing — or try Demo Mode right now without a cable.",
  step3GoToStep1: "Go to Step 1",
  step3TryDemo: "Try Demo Mode",
  selectOsInStep2: "Select an OS in Step 2",
  aboutSummary: "About, Disclaimer, License (Attribution Required) & Feedback",
  advancedSummary: "Advanced Tools, PIT Inspector & Protocol Logs",
  cancel: "Cancel",
  eraseAndInstallBtn: "I Understand — Erase & Install",
};

const AR: WebStrings = {
  locale: "ar",
  dir: "rtl",
  brandSubPrefix: "تثبيت عبر المتصفح WebUSB وهاتف-لهاتف OTG",
  androidApk: "تطبيق Android APK",
  disconnect: "قطع الاتصال",
  notConnected: "غير متصل",
  heroEyebrow: "منصة بروتوكولات العتاد · WEBUSB + OPFS بدون استهلاك ذاكرة",
  heroTitle: "تثبيت أنظمة أندرويد مباشرة عبر USB من المتصفح.",
  heroLead:
    "يكتشف تلقائياً بروتوكول Samsung Odin/LOKE وFastboot متعدد الأقسام وRecovery ADB Sideload مع التحقق من بصمة SHA-256.",
  tabFlasher: "معالج التثبيت USB Flasher",
  tabExplorer: "مستكشف الأجهزة الفوري",
  explorerTitle: "مستكشف أجهزة أندرويد الشامل",
  explorerSearchPlaceholder: "ابحث بالعلامة التجارية أو الطراز أو الاسم الرمزي (Pixel 8, S10+, Nothing)",
  explorerFilterOem: "تصفية حسب الشركة المصنعة",
  explorerAllOems: "كل الشركات المصنعة",
  explorerAllOses: "كل الأنظمة",
  explorerLoading: "جارٍ تحميل فهرس الأجهزة السريع (638+ هاتفاً عبر 56 شركة)...",
  explorerOfflineError:
    "تعذر تحميل دليل الأجهزة — يبدو أنك غير متصل بالإنترنت أو فشل طلب الشبكة. تحقق من الاتصال ثم أعد المحاولة.",
  retryLoadingCatalog: "إعادة المحاولة",
  retry: "إعادة المحاولة",
  stepConnect: "الاتصال",
  stepChooseOs: "اختيار النظام",
  stepRecovery: "الاسترداد",
  stepSideload: "التثبيت",
  step1Heading: "توصيل هاتفك",
  step1Lead:
    "وصّل أي هاتف Samsung Galaxy أو Google Pixel أو Fairphone أو Nothing أو OnePlus أو Motorola أو Xiaomi أو Sony عبر USB لاكتشاف العتاد وحالة قفل البوتلودر والإصدارات المتوافقة.",
  quickStartTitle: "البدء السريع للمرة الأولى (دقيقة واحدة):",
  quickStart1: "1. انسخ صورك وملفاتك المهمة احتياطياً من الهاتف المستهدف.",
  quickStart2:
    "2. على الهاتف المستهدف: الإعدادات ← حول الهاتف ← انقر رقم الإصدار 7 مرات ← خيارات المطور ← فعّل إلغاء قفل OEM وتصحيح USB.",
  quickStart3: "3. وصّل الهاتف عبر كابل USB وانقر زر التوصيل أدناه.",
  riskWarningTitle: "استخدم بحذر وعلى مسؤوليتك الخاصة:",
  riskWarningBody:
    "إلغاء قفل البوتلودر وتثبيت الأنظمة المخصصة يمسح جميع البيانات على الهاتف المستهدف نهائياً. يُقدّم كما هو (AS-IS) دون أي ضمان.",
  connectPhoneUsb: "توصيل الهاتف (USB)",
  connecting: "جارٍ التوصيل...",
  demoPixel8: "تجربة: Google Pixel 8",
  demoSamsung: "تجربة: Samsung Galaxy",
  step2Heading: "اختيار نظام التشغيل",
  step2SearchPlaceholder: "ابحث عن أي هاتف (Pixel 8, Nothing, S10+, Redmi, Realme, Motorola...)",
  browseOses: "تصفح الأنظمة",
  changePhone: "تغيير الهاتف",
  browsingPreview: "معاينة دون اتصال USB",
  step2OfflineError:
    "خطأ في الشبكة أثناء تحميل أنظمة التشغيل — يبدو أنك غير متصل بالإنترنت. تحقق من الاتصال واضغط إعادة المحاولة.",
  step3Heading: "تثبيت الاسترداد المخصص (Recovery)",
  step3ConnectRequired:
    "وصّل هاتفك عبر USB في الخطوة 1 لتفعيل التثبيت — أو جرّب وضع التجربة (Demo Mode) الآن بدون كابل.",
  step3GoToStep1: "الانتقال إلى الخطوة 1",
  step3TryDemo: "تشغيل وضع التجربة",
  selectOsInStep2: "اختر نظام تشغيل في الخطوة 2",
  aboutSummary: "حول التطبيق، إخلاء المسؤولية، الترخيص (Apache-2.0) والملاحظات",
  advancedSummary: "الأدوات المتقدمة، فاحص PIT وسجلات البروتوكول",
  cancel: "إلغاء",
  eraseAndInstallBtn: "أفهم ذلك — مسح وتثبيت",
};

const ES: WebStrings = {
  locale: "es",
  dir: "ltr",
  brandSubPrefix: "WebUSB en navegador y OTG de teléfono a teléfono",
  androidApk: "APK de Android",
  disconnect: "Desconectar",
  notConnected: "No conectado",
  heroEyebrow: "BANCO DE PROTOCOLOS DE HARDWARE · WEBUSB + OPFS CERO RAM",
  heroTitle: "Instalación directa de sistemas Android por USB desde el navegador.",
  heroLead:
    "Detecta Samsung Odin/LOKE, Fastboot disperso multipartición y ADB Sideload con verificación SHA-256 previa.",
  tabFlasher: "Asistente USB Flasher",
  tabExplorer: "Explorador de Dispositivos",
  explorerTitle: "Explorador Universal de Dispositivos Android",
  explorerSearchPlaceholder: "Buscar marca, modelo o nombre clave (Pixel 8, S10+, Nothing)",
  explorerFilterOem: "Filtrar por fabricante",
  explorerAllOems: "Todos los fabricantes",
  explorerAllOses: "Todos los sistemas",
  explorerLoading: "Cargando catálogo rápido (638+ modelos Android de 56 fabricantes)...",
  explorerOfflineError:
    "No se pudo cargar el catálogo de dispositivos — parece que estás sin conexión o falló la red. Comprueba tu conexión e inténtalo de nuevo.",
  retryLoadingCatalog: "Reintentar carga",
  retry: "Reintentar",
  stepConnect: "Conectar",
  stepChooseOs: "Elegir OS",
  stepRecovery: "Recovery",
  stepSideload: "Sideload",
  step1Heading: "Conecta tu teléfono",
  step1Lead:
    "Conecta cualquier Samsung Galaxy, Google Pixel, Fairphone, Nothing, OnePlus, Motorola, Xiaomi o Sony por USB para detectar el hardware y las versiones compatibles.",
  quickStartTitle: "Inicio rápido (1 min):",
  quickStart1: "1. Haz copia de seguridad de tus fotos y archivos importantes del teléfono objetivo.",
  quickStart2:
    "2. En el teléfono objetivo: Ajustes → Información del teléfono → pulsa Número de compilación 7 veces → Opciones de desarrollador → activa Desbloqueo OEM y Depuración USB.",
  quickStart3: "3. Conecta por USB y pulsa Conectar teléfono (USB) abajo.",
  riskWarningTitle: "Úsalo con precaución bajo tu propio riesgo:",
  riskWarningBody:
    "Desbloquear el bootloader e instalar sistemas personalizados borra todos los datos del teléfono. Se ofrece TAL CUAL (AS-IS) sin garantía.",
  connectPhoneUsb: "Conectar teléfono (USB)",
  connecting: "Conectando...",
  demoPixel8: "Demo: Google Pixel 8",
  demoSamsung: "Demo: Samsung Galaxy",
  step2Heading: "Elige el sistema operativo",
  step2SearchPlaceholder: "Buscar cualquier teléfono (Pixel 8, Nothing, S10+, Redmi, Motorola...)",
  browseOses: "Explorar sistemas",
  changePhone: "Cambiar teléfono",
  browsingPreview: "Vista previa sin USB",
  step2OfflineError:
    "Error de red al cargar los sistemas — parece que estás sin conexión. Comprueba Internet y pulsa Reintentar.",
  step3Heading: "Instalar Recovery personalizado",
  step3ConnectRequired:
    "Conecta tu teléfono por USB en el Paso 1 para habilitar la instalación — o prueba el Modo Demo ahora sin cable.",
  step3GoToStep1: "Ir al Paso 1",
  step3TryDemo: "Probar Modo Demo",
  selectOsInStep2: "Selecciona un sistema en el Paso 2",
  aboutSummary: "Acerca de, Aviso Legal, Licencia (Apache-2.0) y Comentarios",
  advancedSummary: "Herramientas Avanzadas, Inspector PIT y Registros",
  cancel: "Cancelar",
  eraseAndInstallBtn: "Entiendo — Borrar e Instalar",
};

const JA: WebStrings = {
  locale: "ja",
  dir: "ltr",
  brandSubPrefix: "ブラウザ WebUSB & スマホ間 OTG フラッシャー",
  androidApk: "Android APK",
  disconnect: "切断",
  notConnected: "未接続",
  heroEyebrow: "ハードウェアプロトコル環境 · WEBUSB + OPFS ゼロRAM",
  heroTitle: "ブラウザからUSB経由でAndroid OSを直接インストール。",
  heroLead:
    "Samsung Odin/LOKE、マルチパーティションFastboot、Recovery ADB SideloadをSHA-256検証付きで自動検出します。",
  tabFlasher: "USB フラッシャー",
  tabExplorer: "端末エクスプローラー",
  explorerTitle: "ユニバーサル Android 端末エクスプローラー",
  explorerSearchPlaceholder: "メーカー・機種名・コードネームを検索 (Pixel 8, S10+, Nothing)",
  explorerFilterOem: "メーカーで絞り込み",
  explorerAllOems: "すべてのメーカー",
  explorerAllOses: "すべてのOS",
  explorerLoading: "端末カタログを読み込み中 (56社・638機種以上)...",
  explorerOfflineError:
    "端末カタログを読み込めませんでした — オフラインまたはネットワークエラーです。接続を確認して再試行してください。",
  retryLoadingCatalog: "カタログを再読み込み",
  retry: "再試行",
  stepConnect: "接続",
  stepChooseOs: "OS選択",
  stepRecovery: "リカバリ",
  stepSideload: "サイドロード",
  step1Heading: "スマートフォンを接続",
  step1Lead:
    "Samsung Galaxy、Google Pixel、Fairphone、Nothing、OnePlus、Motorola、Xiaomi、Sony端末をUSB接続してハードウェアと対応OSを検出します。",
  quickStartTitle: "初回クイックスタート (1分):",
  quickStart1: "1. 対象スマートフォンの大切な写真やデータをバックアップしてください。",
  quickStart2:
    "2. 対象端末で「設定 → デバイス情報 → ビルド番号を7回タップ → 開発者向けオプション」からOEMロック解除とUSBデバッグを有効にします。",
  quickStart3: "3. USB接続して下の「端末を接続 (USB)」をクリックしてください。",
  riskWarningTitle: "自己責任で慎重にご利用ください:",
  riskWarningBody:
    "ブートローダーのアンロックとカスタムOSの書き込みにより端末の全データが消去されます。無保証 (AS-IS) で提供されます。",
  connectPhoneUsb: "端末を接続 (USB)",
  connecting: "接続中...",
  demoPixel8: "デモ: Google Pixel 8",
  demoSamsung: "デモ: Samsung Galaxy",
  step2Heading: "オペレーティングシステムを選択",
  step2SearchPlaceholder: "機種を検索 (Pixel 8, Nothing, S10+, Redmi, Motorola...)",
  browseOses: "OSを検索",
  changePhone: "機種を変更",
  browsingPreview: "プレビュー表示",
  step2OfflineError:
    "OS一覧の読み込み中にネットワークエラーが発生しました — オフラインの可能性があります。接続を確認して再試行してください。",
  step3Heading: "カスタムリカバリをインストール",
  step3ConnectRequired:
    "書き込みを有効にするにはステップ1でUSB接続するか、ケーブル不要のデモモードをお試しください。",
  step3GoToStep1: "ステップ1へ移動",
  step3TryDemo: "デモモードを試す",
  selectOsInStep2: "ステップ2でOSを選択してください",
  aboutSummary: "アプリについて・免責事項・ライセンス (Apache-2.0)・フィードバック",
  advancedSummary: "高度なツール・PITインスペクター・プロトコルログ",
  cancel: "キャンセル",
  eraseAndInstallBtn: "理解しました — 消去してインストール",
};

const DICT: Record<SupportedLocale, WebStrings> = { en: EN, ar: AR, es: ES, ja: JA };

export function detectLocale(): SupportedLocale {
  const candidates: string[] = [];
  if (typeof document !== "undefined") {
    const docLang = (document.documentElement.lang || "").trim().toLowerCase().split(/[-_]/)[0];
    if (docLang && docLang !== "en") {
      candidates.push(docLang);
    }
  }
  if (typeof navigator !== "undefined") {
    if (Array.isArray(navigator.languages)) candidates.push(...navigator.languages);
    if (navigator.language) candidates.push(navigator.language);
  }
  for (const raw of candidates) {
    const code = String(raw || "").trim().toLowerCase().split(/[-_]/)[0];
    if (code === "ar" || code === "es" || code === "ja" || code === "en") {
      return code;
    }
  }
  return "en";
}

export function getStrings(locale: SupportedLocale): WebStrings {
  return DICT[locale] ?? EN;
}
