import React, { useEffect, useState } from 'react';
import { motion, AnimatePresence, MotionConfig, useScroll, useSpring } from 'framer-motion';
import {
  Radio,
  VolumeX,
  Mic,
  Sliders,
  Music,
  Download,
  Share2,
  Gamepad2,
  Sparkles,
  ChevronDown,
  CheckCircle2,
  Menu,
  X,
  Smartphone,
  ShieldCheck,
  Cpu,
} from 'lucide-react';
import InteractiveAppShowcase from './components/InteractiveAppShowcase';
import AdminDashboard from './components/AdminDashboard';
import {
  APK_DOWNLOAD_URL,
  APP_VERSION,
  DEFAULT_SITE_CONTENT,
  SiteContent,
  fetchLiveSiteContent,
} from './data/micGameData';

const ICON_MAP: Record<string, React.ComponentType<{ className?: string }>> = {
  Radio,
  VolumeX,
  Mic,
  Sliders,
  Music,
  Download,
  Share2,
  Gamepad2,
  Sparkles,
};

export default function App() {
  if (typeof window !== 'undefined' && window.location.pathname.startsWith('/admin')) {
    return <AdminDashboard />;
  }
  return (
    <MotionConfig reducedMotion="user">
      <LandingPage />
    </MotionConfig>
  );
}

function LandingPage() {
  const [content, setContent] = useState<SiteContent>(DEFAULT_SITE_CONTENT);
  const [roomCode, setRoomCode] = useState('');
  const [activeTab, setActiveTab] = useState(DEFAULT_SITE_CONTENT.showcaseTabs[0].id);
  const [openFaq, setOpenFaq] = useState<number | null>(0);
  const [mobileMenuOpen, setMobileMenuOpen] = useState(false);

  const { scrollYProgress } = useScroll();
  const scaleX = useSpring(scrollYProgress, { stiffness: 180, damping: 28, restDelta: 0.001 });

  useEffect(() => {
    const params = new URLSearchParams(window.location.search);
    const raw = (params.get('room') || '').replace(/\D/g, '').slice(0, 4);
    if (raw.length === 4) {
      setRoomCode(raw);
    }
    fetchLiveSiteContent().then((live) => {
      setContent(live);
    });
  }, []);

  const intentJoinUrl =
    roomCode.length === 4
      ? `intent://join?room=${encodeURIComponent(roomCode)}#Intent;scheme=micgame;package=com.micgame.app;S.browser_fallback_url=${encodeURIComponent(
          APK_DOWNLOAD_URL
        )};end`
      : '';

  const currentTab =
    content.showcaseTabs.find((t) => t.id === activeTab) || content.showcaseTabs[0];

  return (
    <div className="min-h-screen bg-[#0B0E14] text-white">
      {/* Scroll Progress Bar */}
      <motion.div
        style={{ scaleX }}
        className="fixed inset-x-0 top-0 z-[60] h-[3px] origin-right bg-gradient-to-l from-brand-amber via-brand-cyan to-brand-emerald"
      />

      {/* 1. Sticky Gaming Portal Navbar */}
      <header className="sticky top-0 z-50 border-b border-white/10 bg-[#0B0E14]/90 backdrop-blur-xl">
        <div className="mx-auto flex max-w-6xl items-center justify-between px-4 py-3 sm:px-6">
          <div className="flex items-center gap-3">
            <a href="#" className="group flex items-center gap-2.5">
              <motion.span
                whileHover={{ rotate: [0, -8, 8, 0], scale: 1.06 }}
                transition={{ duration: 0.4 }}
                className="flex h-9 w-9 items-center justify-center rounded-xl bg-brand-amber text-[#0E1117] shadow-glow"
              >
                <Mic className="h-5 w-5" />
              </motion.span>
              <span className="text-xl font-bold tracking-tight text-white">
                Mic <span className="text-brand-amber">Game</span>
              </span>
            </a>
            <span className="hidden rounded-full border border-white/10 bg-white/5 px-2.5 py-0.5 text-[11px] font-semibold text-brand-cyan sm:inline-block">
              v{APP_VERSION}
            </span>
          </div>

          <nav className="hidden items-center gap-7 text-sm font-medium text-slate-300 md:flex">
            <a href="#features" className="transition-colors hover:text-brand-amber">
              المميزات
            </a>
            <a href="#showcase" className="transition-colors hover:text-brand-amber">
              استعراض النظام
            </a>
            <a href="#games" className="transition-colors hover:text-brand-amber">
              الألعاب المدعومة
            </a>
            <a href="#specs" className="transition-colors hover:text-brand-amber">
              المواصفات
            </a>
            <a href="#faq" className="transition-colors hover:text-brand-amber">
              الأسئلة
            </a>
          </nav>

          <div className="flex items-center gap-2.5">
            <motion.a
              href={APK_DOWNLOAD_URL}
              target="_blank"
              rel="noopener noreferrer"
              whileHover={{ y: -2, scale: 1.03 }}
              whileTap={{ scale: 0.97 }}
              className="inline-flex items-center gap-2 rounded-full bg-brand-amber px-5 py-2 text-sm font-bold text-[#0E1117] shadow-glow"
            >
              <Download className="h-4 w-4" />
              <span>{content.navCta}</span>
            </motion.a>
            <button
              type="button"
              aria-label="القائمة"
              onClick={() => setMobileMenuOpen((v) => !v)}
              className="flex h-9 w-9 items-center justify-center rounded-xl border border-white/10 bg-white/5 text-white md:hidden"
            >
              {mobileMenuOpen ? <X className="h-5 w-5" /> : <Menu className="h-5 w-5" />}
            </button>
          </div>
        </div>

        <AnimatePresence>
          {mobileMenuOpen && (
            <motion.div
              initial={{ opacity: 0, height: 0 }}
              animate={{ opacity: 1, height: 'auto' }}
              exit={{ opacity: 0, height: 0 }}
              className="overflow-hidden border-t border-white/10 bg-[#141923] px-5 py-4 md:hidden"
            >
              <div className="flex flex-col gap-3 text-sm font-semibold text-slate-200">
                <a href="#features" onClick={() => setMobileMenuOpen(false)}>
                  المميزات
                </a>
                <a href="#showcase" onClick={() => setMobileMenuOpen(false)}>
                  استعراض النظام
                </a>
                <a href="#games" onClick={() => setMobileMenuOpen(false)}>
                  الألعاب المدعومة
                </a>
                <a href="#specs" onClick={() => setMobileMenuOpen(false)}>
                  المواصفات
                </a>
                <a href="#faq" onClick={() => setMobileMenuOpen(false)}>
                  الأسئلة الشائعة
                </a>
              </div>
            </motion.div>
          )}
        </AnimatePresence>
      </header>

      {/* Direct Room Join Banner when ?room=XXXX is present */}
      <AnimatePresence>
        {roomCode.length === 4 && (
          <motion.div
            initial={{ opacity: 0, y: -12 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -12 }}
            className="mx-auto max-w-6xl px-4 pt-6 sm:px-6"
          >
            <div className="flex flex-col items-center justify-between gap-4 rounded-2xl border border-brand-emerald/40 bg-[#131F1A] p-5 sm:flex-row">
              <div>
                <span className="inline-flex items-center gap-1.5 rounded-full bg-brand-emerald/15 px-3 py-1 text-xs font-bold text-brand-emerald">
                  <Radio className="h-3.5 w-3.5 animate-pulse" /> رابط انضمام مباشر
                </span>
                <h2 className="mt-2 text-xl font-bold text-white">
                  انضم الآن إلى القناة رقم{' '}
                  <span dir="ltr" className="text-brand-amber">
                    #{roomCode}
                  </span>
                </h2>
              </div>
              <div className="flex flex-wrap gap-2.5">
                <a
                  href={intentJoinUrl}
                  className="inline-flex items-center gap-2 rounded-full bg-brand-amber px-6 py-2.5 text-sm font-bold text-[#0E1117]"
                >
                  <Mic className="h-4 w-4" />
                  <span>فتح Mic Game</span>
                </a>
                <a
                  href={APK_DOWNLOAD_URL}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="inline-flex items-center gap-2 rounded-full border border-white/15 bg-white/5 px-5 py-2.5 text-sm font-semibold text-white"
                >
                  <Download className="h-4 w-4" />
                  <span>تحميل من Uptodown</span>
                </a>
              </div>
            </div>
          </motion.div>
        )}
      </AnimatePresence>

      {/* 2. Full-Width Animated Gaming Hero Banner */}
      <section className="relative overflow-hidden border-b border-white/10">
        <img
          src="./images/ld-hero.webp"
          alt="خلفية ألعاب Mic Game"
          className="pointer-events-none absolute inset-0 h-full w-full object-cover opacity-35"
        />
        <div className="pointer-events-none absolute inset-0 bg-gradient-to-t from-[#0B0E14] via-[#0B0E14]/80 to-[#0B0E14]/65" />

        {/* Ambient Animated Glow Orbs */}
        <motion.div
          aria-hidden="true"
          animate={{ x: [0, 26, -12, 0], y: [0, -18, 12, 0], opacity: [0.18, 0.3, 0.18] }}
          transition={{ duration: 9, repeat: Infinity, ease: 'easeInOut' }}
          className="pointer-events-none absolute -top-16 right-10 h-64 w-64 rounded-full bg-brand-amber/25 blur-3xl"
        />
        <motion.div
          aria-hidden="true"
          animate={{ x: [0, -24, 14, 0], y: [0, 20, -14, 0], opacity: [0.14, 0.25, 0.14] }}
          transition={{ duration: 11, repeat: Infinity, ease: 'easeInOut' }}
          className="pointer-events-none absolute bottom-0 left-12 h-72 w-72 rounded-full bg-brand-cyan/20 blur-3xl"
        />

        <div className="relative z-10 mx-auto grid max-w-6xl items-center gap-10 px-4 py-12 sm:px-6 md:grid-cols-12 md:py-16">
          {/* Hero Main Copy */}
          <motion.div
            initial={{ opacity: 0, y: 24 }}
            animate={{ opacity: 1, y: 0 }}
            transition={{ duration: 0.55, ease: 'easeOut' }}
            className="md:col-span-6"
          >
            <motion.div
              initial={{ opacity: 0, scale: 0.92 }}
              animate={{ opacity: 1, scale: 1 }}
              transition={{ duration: 0.4, delay: 0.08 }}
              className="inline-flex items-center gap-2 rounded-full border border-brand-amber/30 bg-brand-amber/10 px-3.5 py-1 text-xs font-bold text-brand-amber"
            >
              <CheckCircle2 className="h-3.5 w-3.5" />
              <span>{content.heroBadge}</span>
            </motion.div>

            <h1 className="mt-5 text-4xl font-bold leading-[1.18] tracking-tight sm:text-5xl">
              {content.heroTitlePrefix}{' '}
              <span className="bg-gradient-to-l from-brand-amber to-amber-300 bg-clip-text text-transparent">
                {content.heroTitleHighlight}
              </span>{' '}
              {content.heroTitleSuffix}
            </h1>

            <p className="mt-4 max-w-xl text-base leading-relaxed text-slate-300">
              {content.heroSubtitle}
            </p>

            {/* Primary Gaming Software Download CTA */}
            <div className="mt-7 flex flex-wrap items-center gap-3.5">
              <motion.a
                href={APK_DOWNLOAD_URL}
                target="_blank"
                rel="noopener noreferrer"
                whileHover={{ y: -3, scale: 1.02 }}
                whileTap={{ scale: 0.98 }}
                className="inline-flex items-center gap-3 rounded-2xl bg-brand-amber px-7 py-4 text-base font-bold text-[#0E1117] shadow-glow transition-all hover:brightness-105"
              >
                <Download className="h-5 w-5" />
                <span>{content.heroPrimaryBtn}</span>
              </motion.a>

              <motion.a
                href="#showcase"
                whileHover={{ y: -2 }}
                whileTap={{ scale: 0.98 }}
                className="inline-flex items-center gap-2 rounded-2xl border border-white/15 bg-white/5 px-6 py-4 text-sm font-bold text-white backdrop-blur-md transition-colors hover:bg-white/10"
              >
                <span>{content.heroSecondaryBtn}</span>
              </motion.a>
            </div>

            {/* Trust Specs Row */}
            <div className="mt-7 flex flex-wrap gap-5 text-xs font-semibold text-slate-300">
              <span className="flex items-center gap-1.5">
                <ShieldCheck className="h-4 w-4 text-brand-emerald" />
                {content.heroTrust1}
              </span>
              <span className="flex items-center gap-1.5">
                <Cpu className="h-4 w-4 text-brand-cyan" />
                {content.heroTrust2}
              </span>
            </div>
          </motion.div>

          {/* Interactive Real Mic Game UI + Floating Button Showcase */}
          <motion.div
            initial={{ opacity: 0, scale: 0.94, y: 18 }}
            animate={{ opacity: 1, scale: 1, y: 0 }}
            transition={{ duration: 0.6, delay: 0.12, ease: 'easeOut' }}
            className="md:col-span-6"
          >
            <InteractiveAppShowcase />
          </motion.div>
        </div>
      </section>

      <main className="mx-auto max-w-6xl px-4 sm:px-6">
        {/* 3. 4 Core Feature Pillars */}
        <section id="features" className="py-14">
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
            {content.pillars.map((item, idx) => {
              const Icon = ICON_MAP[item.icon] || Radio;
              return (
                <motion.div
                  key={`${item.title}-${idx}`}
                  initial={{ opacity: 0, y: 22 }}
                  whileInView={{ opacity: 1, y: 0 }}
                  whileHover={{ y: -6, scale: 1.02 }}
                  viewport={{ once: true, margin: '-40px' }}
                  transition={{ duration: 0.4, delay: idx * 0.07 }}
                  className="rounded-card border border-white/10 bg-[#141923] p-6 transition-colors hover:border-brand-amber/40"
                >
                  <motion.span
                    whileHover={{ rotate: 8, scale: 1.1 }}
                    className={`inline-flex h-11 w-11 items-center justify-center rounded-xl bg-[#0E1117] ${item.accent}`}
                  >
                    <Icon className="h-5 w-5" />
                  </motion.span>
                  <h3 className="mt-4 text-base font-bold text-white">{item.title}</h3>
                  <p className="mt-2 text-xs leading-relaxed text-slate-400">{item.desc}</p>
                </motion.div>
              );
            })}
          </div>
        </section>

        {/* 4. Interactive Feature Showcase Tabs */}
        <section id="showcase" className="py-10">
          <motion.div
            initial={{ opacity: 0, y: 18 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true }}
            transition={{ duration: 0.45 }}
            className="mb-8 text-center"
          >
            <h2 className="text-3xl font-bold sm:text-4xl">
              {content.showcaseHeadingPrefix}{' '}
              <span className="text-brand-amber">{content.showcaseHeadingHighlight}</span>
            </h2>
            <p className="mt-2 text-sm text-slate-400">{content.showcaseSubheading}</p>
          </motion.div>

          <div className="mb-6 flex flex-wrap justify-center gap-2">
            {content.showcaseTabs.map((tab) => {
              const isSelected = activeTab === tab.id;
              return (
                <button
                  key={tab.id}
                  type="button"
                  onClick={() => setActiveTab(tab.id)}
                  className={`relative rounded-full px-5 py-2.5 text-xs font-bold transition-colors sm:text-sm ${
                    isSelected
                      ? 'text-[#0E1117]'
                      : 'border border-white/10 bg-[#141923] text-slate-300 hover:border-white/25'
                  }`}
                >
                  {isSelected && (
                    <motion.span
                      layoutId="showcaseTabPill"
                      transition={{ type: 'spring', stiffness: 360, damping: 28 }}
                      className="absolute inset-0 rounded-full bg-brand-amber shadow-glow"
                    />
                  )}
                  <span className="relative z-10">{tab.label}</span>
                </button>
              );
            })}
          </div>

          <div className="overflow-hidden rounded-[26px] border border-white/10 bg-[#141923] p-6 shadow-elevated md:p-8">
            <AnimatePresence mode="wait">
              <motion.div
                key={currentTab.id}
                initial={{ opacity: 0, y: 14, scale: 0.99 }}
                animate={{ opacity: 1, y: 0, scale: 1 }}
                exit={{ opacity: 0, y: -12, scale: 0.99 }}
                transition={{ duration: 0.3 }}
                className="grid items-center gap-8 md:grid-cols-12"
              >
                <div className="md:col-span-6">
                  <h3 className="text-2xl font-bold text-white">{currentTab.title}</h3>
                  <p className="mt-3 text-sm leading-relaxed text-slate-300">{currentTab.desc}</p>
                  <ul className="mt-5 space-y-2.5">
                    {currentTab.bullets.map((b, i) => (
                      <motion.li
                        key={`${b}-${i}`}
                        initial={{ opacity: 0, x: 10 }}
                        animate={{ opacity: 1, x: 0 }}
                        transition={{ duration: 0.25, delay: i * 0.06 }}
                        className="flex items-center gap-2.5 text-sm text-slate-200"
                      >
                        <CheckCircle2 className="h-4 w-4 shrink-0 text-brand-emerald" />
                        <span>{b}</span>
                      </motion.li>
                    ))}
                  </ul>
                </div>

                <div className="md:col-span-6">
                  <motion.div
                    whileHover={{ scale: 1.02 }}
                    transition={{ duration: 0.3 }}
                    className="overflow-hidden rounded-2xl border border-white/10 bg-[#0E1117]"
                  >
                    <img
                      src={currentTab.image}
                      alt={currentTab.title}
                      loading="lazy"
                      className="aspect-video w-full object-cover"
                    />
                  </motion.div>
                </div>
              </motion.div>
            </AnimatePresence>
          </div>
        </section>

        {/* 5. Supported Games Strip */}
        <section id="games" className="py-12">
          <motion.div
            initial={{ opacity: 0, y: 16 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true }}
            className="mb-8 flex flex-col items-start justify-between gap-2 sm:flex-row sm:items-end"
          >
            <div>
              <h2 className="text-2xl font-bold sm:text-3xl">{content.gamesHeading}</h2>
              <p className="mt-1 text-sm text-slate-400">{content.gamesSubheading}</p>
            </div>
          </motion.div>

          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
            {content.supportedGames.map((g, idx) => (
              <motion.div
                key={`${g.name}-${idx}`}
                initial={{ opacity: 0, y: 16 }}
                whileInView={{ opacity: 1, y: 0 }}
                whileHover={{ y: -5, scale: 1.03 }}
                viewport={{ once: true, margin: '-30px' }}
                transition={{ duration: 0.35, delay: idx * 0.05 }}
                className="rounded-2xl border border-white/10 bg-[#141923] p-4 text-center transition-colors hover:border-brand-cyan/40"
              >
                <div className="mx-auto flex h-10 w-10 items-center justify-center rounded-xl bg-[#0E1117] text-brand-cyan">
                  <Gamepad2 className="h-5 w-5" />
                </div>
                <div dir="ltr" className="mt-3 text-xs font-bold text-white">
                  {g.name}
                </div>
                <div className="mt-1 text-[11px] text-slate-400">{g.genre}</div>
              </motion.div>
            ))}
          </div>
        </section>

        {/* 6. 4-Step How It Works */}
        <section className="py-10">
          <motion.h2
            initial={{ opacity: 0, y: 16 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true }}
            className="mb-8 text-center text-2xl font-bold sm:text-3xl"
          >
            {content.stepsHeadingPrefix}{' '}
            <span className="text-brand-amber">{content.stepsHeadingHighlight}</span>
          </motion.h2>
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
            {content.howItWorks.map((step, idx) => {
              const Icon = ICON_MAP[step.icon] || Sparkles;
              return (
                <motion.div
                  key={step.step}
                  initial={{ opacity: 0, y: 20 }}
                  whileInView={{ opacity: 1, y: 0 }}
                  whileHover={{ y: -5 }}
                  viewport={{ once: true, margin: '-30px' }}
                  transition={{ duration: 0.38, delay: idx * 0.07 }}
                  className="rounded-2xl border border-white/10 bg-[#141923] p-5 transition-colors hover:border-brand-amber/35"
                >
                  <div className="flex items-center justify-between">
                    <span className="flex h-10 w-10 items-center justify-center rounded-xl bg-brand-amber/15 text-brand-amber">
                      <Icon className="h-5 w-5" />
                    </span>
                    <span dir="ltr" className="text-xl font-bold text-slate-600">
                      {step.step}
                    </span>
                  </div>
                  <h3 className="mt-4 text-base font-bold text-white">{step.title}</h3>
                  <p className="mt-1.5 text-xs leading-relaxed text-slate-400">{step.desc}</p>
                </motion.div>
              );
            })}
          </div>
        </section>

        {/* 7. Technical Specs Strip */}
        <section id="specs" className="py-10">
          <motion.div
            initial={{ opacity: 0, y: 20 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true }}
            transition={{ duration: 0.45 }}
            className="overflow-hidden rounded-[24px] border border-white/10 bg-[#141923]"
          >
            <div className="border-b border-white/10 px-6 py-4">
              <h2 className="text-lg font-bold text-white">{content.specsHeading}</h2>
            </div>
            <div className="divide-y divide-white/5">
              {content.specs.map((sp, idx) => (
                <div
                  key={`${sp.label}-${idx}`}
                  className="flex flex-col justify-between gap-1 px-6 py-3.5 text-sm transition-colors hover:bg-white/[0.02] sm:flex-row sm:items-center"
                >
                  <span className="text-slate-400">{sp.label}</span>
                  <span className="font-semibold text-white">{sp.value}</span>
                </div>
              ))}
            </div>
          </motion.div>
        </section>

        {/* 8. FAQ Accordion */}
        <section id="faq" className="mx-auto max-w-3xl py-12">
          <motion.h2
            initial={{ opacity: 0, y: 16 }}
            whileInView={{ opacity: 1, y: 0 }}
            viewport={{ once: true }}
            className="mb-7 text-center text-2xl font-bold sm:text-3xl"
          >
            {content.faqHeading}
          </motion.h2>
          <div className="space-y-3">
            {content.faqs.map((faq, idx) => {
              const isOpen = openFaq === idx;
              return (
                <motion.div
                  key={`${faq.q}-${idx}`}
                  initial={{ opacity: 0, y: 12 }}
                  whileInView={{ opacity: 1, y: 0 }}
                  viewport={{ once: true }}
                  transition={{ duration: 0.3, delay: idx * 0.04 }}
                  className="overflow-hidden rounded-2xl border border-white/10 bg-[#141923]"
                >
                  <button
                    type="button"
                    aria-expanded={isOpen}
                    onClick={() => setOpenFaq(isOpen ? null : idx)}
                    className="flex w-full items-center justify-between gap-4 px-5 py-4 text-right text-sm font-bold text-white hover:bg-white/[0.02]"
                  >
                    <span>{faq.q}</span>
                    <ChevronDown
                      className={`h-4 w-4 shrink-0 text-slate-400 transition-transform ${
                        isOpen ? 'rotate-180 text-brand-amber' : ''
                      }`}
                    />
                  </button>
                  <AnimatePresence initial={false}>
                    {isOpen && (
                      <motion.div
                        initial={{ height: 0, opacity: 0 }}
                        animate={{ height: 'auto', opacity: 1 }}
                        exit={{ height: 0, opacity: 0 }}
                        transition={{ duration: 0.25 }}
                        className="overflow-hidden"
                      >
                        <p className="border-t border-white/5 px-5 pb-4 pt-3 text-xs leading-relaxed text-slate-300 sm:text-sm">
                          {faq.a}
                        </p>
                      </motion.div>
                    )}
                  </AnimatePresence>
                </motion.div>
              );
            })}
          </div>
        </section>

        {/* 9. Grand Closing Download CTA */}
        <motion.section
          initial={{ opacity: 0, y: 24, scale: 0.98 }}
          whileInView={{ opacity: 1, y: 0, scale: 1 }}
          viewport={{ once: true }}
          transition={{ duration: 0.5 }}
          className="relative mb-14 overflow-hidden rounded-[28px] border border-brand-amber/30 bg-gradient-to-br from-[#1B1710] via-[#141923] to-[#0E1117] px-6 py-12 text-center shadow-elevated"
        >
          <span className="inline-flex items-center gap-2 rounded-full bg-brand-amber/15 px-3.5 py-1 text-xs font-bold text-brand-amber">
            <Smartphone className="h-3.5 w-3.5" /> {content.ctaBadge}
          </span>
          <h2 className="mt-4 text-3xl font-bold text-white sm:text-4xl">
            {content.ctaTitlePrefix} <span className="text-brand-amber">{content.ctaTitleHighlight}</span>{' '}
            {content.ctaTitleSuffix}
          </h2>
          <p className="mx-auto mt-2.5 max-w-xl text-sm text-slate-300">{content.ctaSubtitle}</p>
          <div className="mt-7 flex flex-wrap items-center justify-center gap-3">
            <motion.a
              href={APK_DOWNLOAD_URL}
              target="_blank"
              rel="noopener noreferrer"
              whileHover={{ y: -3, scale: 1.03 }}
              whileTap={{ scale: 0.97 }}
              className="inline-flex items-center gap-2.5 rounded-full bg-brand-amber px-7 py-3.5 text-sm font-bold text-[#0E1117] shadow-glow"
            >
              <Download className="h-5 w-5" />
              <span>{content.ctaButtonText}</span>
            </motion.a>
            <span className="rounded-full border border-white/15 bg-white/5 px-5 py-3 text-xs font-semibold text-slate-400">
              {content.ctaSecondaryBadge}
            </span>
          </div>
        </motion.section>
      </main>

      {/* 10. Clean Gaming Portal Footer */}
      <footer className="border-t border-white/10 bg-[#080A0F]">
        <div className="mx-auto flex max-w-6xl flex-col items-center justify-between gap-4 px-6 py-8 text-xs text-slate-400 sm:flex-row">
          <div className="flex items-center gap-2 font-bold text-white">
            <Mic className="h-4 w-4 text-brand-amber" />
            <span>Mic Game</span>
            <span className="font-normal text-slate-400">• {content.footerCopyright}</span>
          </div>
          <div className="flex items-center gap-6">
            <a href="#features" className="hover:text-white">
              المميزات
            </a>
            <a href="#specs" className="hover:text-white">
              المواصفات
            </a>
            <a href="./privacy.html" className="font-semibold text-brand-cyan hover:underline">
              سياسة الخصوصية
            </a>
          </div>
        </div>
      </footer>
    </div>
  );
}
