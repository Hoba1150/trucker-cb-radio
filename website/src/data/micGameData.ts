export const APK_DOWNLOAD_URL =
  'https://raw.githubusercontent.com/Hoba1150/trucker-cb-radio/main/server/updates/MicGame.apk';

export const APP_VERSION = '2.0.0';
export const APP_SIZE = '19.3 MB';

export const FIREBASE_PROJECT_ID = 'mic-game-stats-2026';
export const FIREBASE_API_KEY = 'AIzaSyBN29nsd-yv9DWAiCbJighbTXb650gf7VQ';
export const SITE_CONTENT_DOC_URL = `https://firestore.googleapis.com/v1/projects/${FIREBASE_PROJECT_ID}/databases/(default)/documents/site_content/landing`;

export const CORE_PILLARS = [
  {
    title: 'صوت نقي بلا تقطيع',
    desc: 'أداء صوتي مستقر وفائق الوضوح حتى مع ضعف الإنترنت أو التنقل بين الشبكات.',
    icon: 'Radio',
    accent: 'text-brand-amber',
  },
  {
    title: 'خفض صوت اللعبة تلقائياً',
    desc: 'يوازن صوت اللعبة أثناء حديثك مع عزل ذكي للضوضاء ليصل صوتك بوضوح تام.',
    icon: 'VolumeX',
    accent: 'text-brand-cyan',
  },
  {
    title: 'قوائم HUD عائمة مدمجة',
    desc: 'تحكم بصوت كل لاعب (0%–200%) وأرسل تنبيهات سريعة دون حجب شاشة اللعب.',
    icon: 'Sliders',
    accent: 'text-brand-emerald',
  },
  {
    title: 'تخصيص الأصوات والتنبيهات',
    desc: 'اختر نغماتك المفضلة من الهاتف أو من التطبيق وخصص تنبيهاتك الخاصة.',
    icon: 'Music',
    accent: 'text-brand-amber',
  },
];

export const SHOWCASE_TABS = [
  {
    id: 'engine',
    label: 'جودة الصوت والثبات',
    title: 'تواصل فوري مستقر حتى على الباقات الضعيفة',
    desc: 'صُمم Mic Game ليمنحك صوتاً صافياً واستجابة لحظية أثناء اللعب مع استهلاك منخفض جداً لبيانات الإنترنت والبطارية.',
    bullets: [
      'ثبات ممتاز على شبكات الجيل الرابع والخامس والواي فاي',
      'توفير تلقائي للباقة أثناء الصمت',
      'إعادة سماع آخر 10 ثوانٍ من المحادثة بضغطة واحدة',
    ],
    image: './images/ld-audio.webp',
  },
  {
    id: 'overlay',
    label: 'الزر العائم والـ HUD',
    title: 'تحكم كامل فوق أي لعبة بلمسة واحدة',
    desc: 'زر دائري أنيق بأربعة أزرار محيطة سريعة: قائمة المتصلين، التفاعلات السريعة، التنبيهات، والإغلاق — دون إزعاج أثناء اللعب.',
    bullets: [
      '3 أوضاع تشغيل: اضغط للتحدث، فتح مستمر، أو التقاط صوتي ذكي',
      'تعديل حجم الزر العائم وشفافيته ولونه المفضل',
      'تعليق تلقائي فوري عند ورود مكالمة هاتفية',
    ],
    image: './images/hero-art.webp',
  },
  {
    id: 'games',
    label: 'متوافق مع كل الألعاب',
    title: 'مصمم لقوافل الشاحنات وألعاب السكواد',
    desc: 'يعمل Mic Game بسلاسة فوق جميع ألعاب الأندرويد الجماعية دون التأثير على سلاسة اللعبة أو أزرار التحكم.',
    bullets: [
      'لا يحتاج حساباً أو تسجيلاً معقداً',
      'دعم استثناء توفير البطارية لاستمرار العمل في الخلفية',
      'روابط دعوة مباشرة تفتح القناة لأصدقائك بضغطة واحدة',
    ],
    image: './images/ld-games.webp',
  },
  {
    id: 'updates',
    label: 'تحديثات وتخصيص كامل',
    title: 'تجربة متجددة وتخصيص يناسب أسلوبك',
    desc: 'واجهة حديثة بصفحات متكاملة تتيح لك تخصيص أصواتك وتنبيهاتك، ومتابعة التحديثات الجديدة وتحميلها مباشرة من داخل التطبيق.',
    bullets: [
      'شاشة تحديثات كاملة وواضحة داخل التطبيق',
      'إمكانية إضافة نغماتك الخاصة للتنبيهات وفتح وغلق المايك',
      'مجاني بالكامل بدون قيود',
    ],
    image: './images/tech-repair.webp',
  },
];

export const SUPPORTED_GAMES = [
  { name: 'Truckers of Europe 3', genre: 'محاكاة شاحنات' },
  { name: 'PUBG Mobile', genre: 'باتل رويال' },
  { name: 'Free Fire', genre: 'باتل رويال' },
  { name: 'COD Mobile', genre: 'تصويب تكتيكي' },
  { name: 'CarX Street', genre: 'سباقات مفتوحة' },
  { name: 'Minecraft & Roblox', genre: 'ألعاب جماعية' },
];

export const SPECS = [
  { label: 'نظام التشغيل المطلوب', value: 'Android 7.0 فأحدث' },
  { label: 'الإصدار الحالي والحجم', value: `v${APP_VERSION} • ${APP_SIZE}` },
  { label: 'طريقة العمل', value: 'زر عائم فوري فوق الألعاب بدون روت' },
  { label: 'التكلفة', value: 'مجاني 100% بالكامل' },
];

export const HOW_IT_WORKS = [
  {
    step: '01',
    title: 'حمّل وثبّت التطبيق',
    desc: 'نزّل MicGame.apk وامنح إذن الميكروفون والظهور فوق التطبيقات.',
    icon: 'Download',
  },
  {
    step: '02',
    title: 'اختر كود القناة',
    desc: 'أدخل كوداً من 4 أرقام وشاركه كرابط مباشر مع أصدقائك.',
    icon: 'Share2',
  },
  {
    step: '03',
    title: 'افتح الزر العائم',
    desc: 'شغّل الراديو وانتقل إلى لعبتك المفضلة بملء الشاشة.',
    icon: 'Gamepad2',
  },
  {
    step: '04',
    title: 'تحدث وتفاعل فوراً',
    desc: 'تكلّم بنقاء مع خفض صوت اللعبة، وأرسل تنبيهات وتفاعلات.',
    icon: 'Sparkles',
  },
];

export const FAQS = [
  {
    q: 'هل التطبيق مجاني فعلاً وهل يعمل مع كل الألعاب؟',
    a: 'نعم، Mic Game مجاني 100% بدون أي اشتراكات، ويعمل بزر عائم فوق أي لعبة على الأندرويد.',
  },
  {
    q: 'لماذا يطلب التطبيق إذن «الظهور فوق التطبيقات»؟',
    a: 'هذا الإذن ضروري لعرض زر التحدث العائم والإشعارات الشفافة أثناء وجودك داخل اللعبة دون الخروج منها.',
  },
  {
    q: 'كيف يمنع التطبيق إغلاق الصوت في الخلفية على شاومي وأوبو وسامسونج؟',
    a: 'من صفحة الإعدادات داخل التطبيق اضغط «تفعيل استثناء توفير البطارية» ليعمل الزر العائم باستمرار أثناء اللعب.',
  },
  {
    q: 'هل يستهلك التطبيق إنترنت كثيراً؟',
    a: 'لا، التطبيق مصمم ليعمل بكفاءة عالية وبأقل استهلاك ممكن لبيانات الهاتف أثناء اللعب.',
  },
];

export interface SiteContent {
  navCta: string;
  heroBadge: string;
  heroTitlePrefix: string;
  heroTitleHighlight: string;
  heroTitleSuffix: string;
  heroSubtitle: string;
  heroPrimaryBtn: string;
  heroSecondaryBtn: string;
  heroTrust1: string;
  heroTrust2: string;
  pillars: { title: string; desc: string; icon: string; accent: string }[];
  showcaseHeadingPrefix: string;
  showcaseHeadingHighlight: string;
  showcaseSubheading: string;
  showcaseTabs: {
    id: string;
    label: string;
    title: string;
    desc: string;
    bullets: string[];
    image: string;
  }[];
  gamesHeading: string;
  gamesSubheading: string;
  supportedGames: { name: string; genre: string }[];
  stepsHeadingPrefix: string;
  stepsHeadingHighlight: string;
  howItWorks: { step: string; title: string; desc: string; icon: string }[];
  specsHeading: string;
  specs: { label: string; value: string }[];
  faqHeading: string;
  faqs: { q: string; a: string }[];
  ctaBadge: string;
  ctaTitlePrefix: string;
  ctaTitleHighlight: string;
  ctaTitleSuffix: string;
  ctaSubtitle: string;
  ctaButtonText: string;
  ctaSecondaryBadge: string;
  footerCopyright: string;
}

export const DEFAULT_SITE_CONTENT: SiteContent = {
  navCta: 'تحميل مجاني',
  heroBadge: `الإصدار الرسمي v${APP_VERSION} • حجم ${APP_SIZE}`,
  heroTitlePrefix: 'تواصل صوتي',
  heroTitleHighlight: 'بلا تقطيع',
  heroTitleSuffix: 'فوق جميع ألعاب الأندرويد',
  heroSubtitle:
    'تحدث مع فريقك وقوافل أصدقائك بجودة صوت عالية بلا تقطيع مع زر عائم ذكي، خفض تلقائي لصوت اللعبة، وتخصيص كامل للأصوات والتنبيهات.',
  heroPrimaryBtn: 'تحميل MicGame.apk',
  heroSecondaryBtn: 'اكتشف المميزات',
  heroTrust1: 'موقّع رسمياً وخالٍ من الإعلانات المزعجة',
  heroTrust2: 'يعمل فوق كل الألعاب بدون روت',
  pillars: CORE_PILLARS,
  showcaseHeadingPrefix: 'تقنية مصممة',
  showcaseHeadingHighlight: 'لأقصى استقرار أثناء اللعب',
  showcaseSubheading: 'استعرض قدرات التطبيق الحقيقية من محرك الصوت إلى التخصيص الكامل',
  showcaseTabs: SHOWCASE_TABS,
  gamesHeading: 'يعمل بسلاسة فوق جميع الألعاب',
  gamesSubheading: 'بدون تعديل على ملفات اللعبة — يعمل كزر عائم مستقل فوق أي تطبيق.',
  supportedGames: SUPPORTED_GAMES,
  stepsHeadingPrefix: 'ابدأ في',
  stepsHeadingHighlight: '4 خطوات سريعة',
  howItWorks: HOW_IT_WORKS,
  specsHeading: 'المواصفات الفنية ومتطلبات التشغيل',
  specs: SPECS,
  faqHeading: 'الأسئلة الشائعة',
  faqs: FAQS,
  ctaBadge: 'جاهز للتجربة الآن',
  ctaTitlePrefix: 'حمّل',
  ctaTitleHighlight: 'Mic Game',
  ctaTitleSuffix: 'وانضم لقناتك الصوتية الآن',
  ctaSubtitle: `نسخة رسمية موقّعة جاهزة للتثبيت المباشر على الأندرويد بحجم ${APP_SIZE}.`,
  ctaButtonText: `تحميل مباشر MicGame.apk (v${APP_VERSION})`,
  ctaSecondaryBadge: 'Google Play (قريباً)',
  footerCopyright: 'جميع الحقوق محفوظة © عبدالوهاب محمد',
};

export function mergeSiteContent(raw: Partial<SiteContent> | null | undefined): SiteContent {
  if (!raw || typeof raw !== 'object') return DEFAULT_SITE_CONTENT;
  return {
    ...DEFAULT_SITE_CONTENT,
    ...raw,
    pillars: Array.isArray(raw.pillars) && raw.pillars.length > 0 ? raw.pillars : DEFAULT_SITE_CONTENT.pillars,
    showcaseTabs:
      Array.isArray(raw.showcaseTabs) && raw.showcaseTabs.length > 0
        ? raw.showcaseTabs
        : DEFAULT_SITE_CONTENT.showcaseTabs,
    supportedGames:
      Array.isArray(raw.supportedGames) && raw.supportedGames.length > 0
        ? raw.supportedGames
        : DEFAULT_SITE_CONTENT.supportedGames,
    howItWorks:
      Array.isArray(raw.howItWorks) && raw.howItWorks.length > 0
        ? raw.howItWorks
        : DEFAULT_SITE_CONTENT.howItWorks,
    specs: Array.isArray(raw.specs) && raw.specs.length > 0 ? raw.specs : DEFAULT_SITE_CONTENT.specs,
    faqs: Array.isArray(raw.faqs) && raw.faqs.length > 0 ? raw.faqs : DEFAULT_SITE_CONTENT.faqs,
  };
}

export async function fetchLiveSiteContent(): Promise<SiteContent> {
  try {
    const res = await fetch(`${SITE_CONTENT_DOC_URL}?key=${FIREBASE_API_KEY}`, { cache: 'no-store' });
    if (!res.ok) return DEFAULT_SITE_CONTENT;
    const doc = await res.json();
    const rawJson = doc?.fields?.payloadJson?.stringValue;
    if (!rawJson) return DEFAULT_SITE_CONTENT;
    const parsed = JSON.parse(rawJson) as Partial<SiteContent>;
    return mergeSiteContent(parsed);
  } catch {
    return DEFAULT_SITE_CONTENT;
  }
}
