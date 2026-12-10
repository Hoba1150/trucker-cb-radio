import React, { useState } from 'react';
import { motion, AnimatePresence } from 'framer-motion';
import {
  Mic,
  Users,
  X,
  Zap,
  Smile,
  Volume2,
  VolumeX,
  RotateCcw,
  Radio,
  AlertTriangle,
  Swords,
  OctagonAlert,
  LifeBuoy,
} from 'lucide-react';

/**
 * Interactive recreation of the actual Mic Game Floating Overlay (`overlay_walkie.xml`)
 * and Main Screen (`activity_main.xml`) using authentic app colors & controls.
 */
export default function InteractiveAppShowcase() {
  const [talking, setTalking] = useState(false);
  const [activePopup, setActivePopup] = useState<'none' | 'peers' | 'alerts' | 'emoji'>('none');
  const [bannerText, setBannerText] = useState<string | null>(null);
  const [micMode, setMicMode] = useState<'ptt' | 'toggle' | 'vox'>('ptt');
  const [peerVol, setPeerVol] = useState(120);
  const [peerMuted, setPeerMuted] = useState(false);

  const showBanner = (msg: string) => {
    setBannerText(msg);
    setTimeout(() => {
      setBannerText((cur) => (cur === msg ? null : cur));
    }, 2200);
  };

  return (
    <div className="relative mx-auto flex w-full max-w-[430px] flex-col items-center">
      {/* Top Floating Banner Preview */}
      <AnimatePresence>
        {bannerText && (
          <motion.div
            initial={{ opacity: 0, y: -10 }}
            animate={{ opacity: 1, y: 0 }}
            exit={{ opacity: 0, y: -10 }}
            className="absolute -top-4 z-30 rounded-full border-2 border-brand-amber bg-[#121417]/90 px-4 py-1.5 text-xs font-bold text-white shadow-elevated backdrop-blur-md"
          >
            {bannerText}
          </motion.div>
        )}
      </AnimatePresence>

      {/* Authentic Dark Mic Game Phone Card */}
      <div className="relative w-full overflow-hidden rounded-[28px] border border-white/10 bg-[#0E1117] p-4 shadow-elevated">
        {/* Mini App Header */}
        <div className="flex items-center justify-between border-b border-white/5 pb-3">
          <div className="flex items-center gap-2">
            <span className="flex h-7 w-7 items-center justify-center rounded-full bg-brand-amber/15 text-brand-amber">
              <Mic className="h-4 w-4" />
            </span>
            <span className="text-sm font-bold text-brand-amber">Mic Game</span>
            <span className="rounded-full bg-[#1A1F28] px-2 py-0.5 text-[10px] font-bold text-slate-300">
              1.7.0
            </span>
          </div>
          <span className="rounded-full bg-[#182821] px-2.5 py-0.5 text-[10px] font-bold text-brand-emerald">
            ● متصل: 6 • مباشر HD
          </span>
        </div>

        {/* Salawat Banner (authentic main screen element) */}
        <div className="mt-3 rounded-xl border border-[#1B5E20] bg-[#1A1F28] py-1.5 text-center text-[11px] font-bold text-brand-emerald">
          اللهم صلِّ وسلم على نبينا محمد ﷺ
        </div>

        {/* Interactive Channel & Mode Box */}
        <div className="mt-3 rounded-2xl border border-[#2A3240] bg-[#1A1F28] p-3">
          <div className="flex items-center justify-between text-xs text-slate-300">
            <span>كود القناة</span>
            <span dir="ltr" className="font-mono text-base font-bold tracking-widest text-brand-emerald">
              4829
            </span>
          </div>
          <div className="mt-2.5 grid grid-cols-3 gap-1.5 text-[10.5px] font-bold">
            {(
              [
                ['ptt', 'ضغط للتحدث'],
                ['toggle', 'فتح مستمر'],
                ['vox', 'تلقائي VOX'],
              ] as const
            ).map(([id, label]) => (
              <button
                key={id}
                type="button"
                onClick={() => setMicMode(id)}
                className={`rounded-xl py-1.5 transition-colors ${
                  micMode === id
                    ? 'bg-brand-amber text-[#0E1117]'
                    : 'bg-[#0E1117] text-slate-400 hover:text-white'
                }`}
              >
                {label}
              </button>
            ))}
          </div>
        </div>

        {/* Real Floating Button Interactive Stage (recreating overlay_walkie.xml) */}
        <div className="relative mt-3 flex min-h-[210px] items-center justify-between gap-3 rounded-2xl border border-white/5 bg-gradient-to-br from-[#121824] to-[#0B0E14] p-4">
          {/* The Real Floating Button Hub */}
          <div className="relative flex h-[112px] w-[112px] shrink-0 items-center justify-center">
            {/* Live AudioWaveView Ring */}
            {talking && (
              <motion.span
                initial={{ scale: 0.85, opacity: 0.8 }}
                animate={{ scale: 1.32, opacity: 0 }}
                transition={{ duration: 0.85, repeat: Infinity }}
                className="absolute h-[84px] w-[84px] rounded-full border-2 border-[#FF5252]"
              />
            )}

            {/* Main Circular 74dp Button */}
            <button
              type="button"
              onMouseDown={() => micMode === 'ptt' && setTalking(true)}
              onMouseUp={() => micMode === 'ptt' && setTalking(false)}
              onMouseLeave={() => micMode === 'ptt' && setTalking(false)}
              onClick={() => micMode !== 'ptt' && setTalking((v) => !v)}
              className={`relative z-10 flex h-[76px] w-[76px] flex-col items-center justify-center rounded-full border-[3px] transition-all select-none ${
                talking
                  ? 'border-[#FF5252] bg-[#3A1418] shadow-[0_0_24px_rgba(255,82,82,0.5)]'
                  : 'border-brand-amber bg-[#1E2229]/95 shadow-[0_0_20px_rgba(255,152,0,0.2)]'
              }`}
              title="اضغط للتجربة"
            >
              {talking ? (
                <Radio className="h-5 w-5 text-[#FF5252]" />
              ) : (
                <Mic className="h-5 w-5 text-brand-amber" />
              )}
              <span className="mt-0.5 text-[9.5px] font-bold text-white">
                {talking ? 'تتكلم' : micMode === 'vox' ? 'تلقائي' : 'تحدث'}
              </span>
              <span className="mt-0.5 rounded-full bg-black/60 px-2 text-[9px] font-bold text-brand-emerald">
                6
              </span>
            </button>

            {/* Top-Start: Peers Toggle */}
            <button
              type="button"
              aria-label="المتصلون"
              onClick={() => setActivePopup((p) => (p === 'peers' ? 'none' : 'peers'))}
              className={`absolute right-0 top-0 z-20 flex h-6 w-6 items-center justify-center rounded-full border text-white transition-transform hover:scale-110 ${
                activePopup === 'peers'
                  ? 'border-brand-cyan bg-brand-cyan/20 text-brand-cyan'
                  : 'border-white/20 bg-[#141923]'
              }`}
            >
              <Users className="h-3 w-3" />
            </button>

            {/* Top-End: Close */}
            <button
              type="button"
              aria-label="إغلاق القائمة"
              onClick={() => setActivePopup('none')}
              className="absolute left-0 top-0 z-20 flex h-6 w-6 items-center justify-center rounded-full border border-white/20 bg-[#141923] text-[#FF5252] transition-transform hover:scale-110"
            >
              <X className="h-3 w-3" />
            </button>

            {/* Bottom-Start: Tactical Alerts */}
            <button
              type="button"
              aria-label="تنبيهات سريعة"
              onClick={() => setActivePopup((p) => (p === 'alerts' ? 'none' : 'alerts'))}
              className={`absolute bottom-0 right-0 z-20 flex h-6 w-6 items-center justify-center rounded-full border text-[#FFD600] transition-transform hover:scale-110 ${
                activePopup === 'alerts'
                  ? 'border-[#FFD600] bg-[#FFD600]/20'
                  : 'border-white/20 bg-[#141923]'
              }`}
            >
              <Zap className="h-3 w-3" />
            </button>

            {/* Bottom-End: Emoji */}
            <button
              type="button"
              aria-label="تفاعل سريع"
              onClick={() => setActivePopup((p) => (p === 'emoji' ? 'none' : 'emoji'))}
              className={`absolute bottom-0 left-0 z-20 flex h-6 w-6 items-center justify-center rounded-full border text-brand-amber transition-transform hover:scale-110 ${
                activePopup === 'emoji'
                  ? 'border-brand-amber bg-brand-amber/20'
                  : 'border-white/20 bg-[#141923]'
              }`}
            >
              <Smile className="h-3 w-3" />
            </button>
          </div>

          {/* Interactive HUD Popup Display */}
          <div className="flex-1">
            {activePopup === 'none' && (
              <div className="rounded-xl border border-white/10 bg-[#151A24]/80 p-3 text-right">
                <div className="text-xs font-bold text-brand-amber">جرّب الزر العائم الحقيقي</div>
                <p className="mt-1 text-[11px] leading-relaxed text-slate-300">
                  اضغط على زر المايك في المنتصف أو اختبر الأيقونات المحيطة (المتصلون، التنبيهات، الإيموجي).
                </p>
              </div>
            )}

            {activePopup === 'peers' && (
              <div className="rounded-xl border border-brand-amber/70 bg-[#10141C]/90 p-2.5 text-[11px]">
                <div className="mb-1.5 flex items-center justify-between font-bold text-brand-amber">
                  <span>القناة (6)</span>
                  <button type="button" onClick={() => setActivePopup('none')} className="text-[#FF5252]">
                    <X className="h-3.5 w-3.5" />
                  </button>
                </div>
                <div className="flex items-center gap-1.5 rounded-lg bg-[#1B222D] px-2 py-1">
                  <span className="h-2 w-2 rounded-full bg-brand-emerald" />
                  <span className="truncate font-semibold text-white">أحمد</span>
                  <input
                    type="range"
                    min={0}
                    max={200}
                    value={peerMuted ? 0 : peerVol}
                    onChange={(e) => {
                      setPeerMuted(false);
                      setPeerVol(Number(e.target.value));
                    }}
                    className="h-1 flex-1 accent-brand-amber"
                  />
                  <button type="button" onClick={() => setPeerMuted((m) => !m)} className="text-slate-300">
                    {peerMuted ? <VolumeX className="h-3.5 w-3.5" /> : <Volume2 className="h-3.5 w-3.5" />}
                  </button>
                </div>
                <div className="mt-1.5 flex gap-1.5 text-[10px]">
                  <button
                    type="button"
                    onClick={() => showBanner('إعادة تشغيل آخر 10 ثوانٍ')}
                    className="flex flex-1 items-center justify-center gap-1 rounded-lg bg-[#1E2D36] py-1 font-semibold text-brand-cyan"
                  >
                    <RotateCcw className="h-3 w-3" /> 10ث
                  </button>
                  <button
                    type="button"
                    onClick={() => setPeerMuted((m) => !m)}
                    className="flex-1 rounded-lg bg-[#252C38] py-1 font-semibold text-[#FFCC80]"
                  >
                    {peerMuted ? 'تشغيل الكل' : 'كتم الكل'}
                  </button>
                </div>
              </div>
            )}

            {activePopup === 'alerts' && (
              <div className="rounded-xl border border-brand-amber/70 bg-[#10141C]/90 p-2.5 text-[10.5px]">
                <div className="mb-1.5 flex items-center justify-between font-bold text-brand-amber">
                  <span>تنبيه سريع</span>
                  <button type="button" onClick={() => setActivePopup('none')} className="text-[#FF5252]">
                    <X className="h-3.5 w-3.5" />
                  </button>
                </div>
                <div className="grid grid-cols-2 gap-1.5">
                  {[
                    { label: 'انتبه / خطر', Icon: AlertTriangle, cls: 'border-brand-amber' },
                    { label: 'عدو قريب', Icon: Swords, cls: 'border-[#FF5252]' },
                    { label: 'توقف / تراجع', Icon: OctagonAlert, cls: 'border-[#FF5252]' },
                    { label: 'أحتاج مساعدة', Icon: LifeBuoy, cls: 'border-[#E040FB]' },
                  ].map((al) => (
                    <button
                      key={al.label}
                      type="button"
                      onClick={() => {
                        setActivePopup('none');
                        showBanner(`${al.label} • أنت`);
                      }}
                      className={`flex items-center gap-1 rounded-lg border ${al.cls} bg-[#1B222D] px-2 py-1.5 font-semibold text-white hover:brightness-110`}
                    >
                      <al.Icon className="h-3 w-3 shrink-0" />
                      <span className="truncate">{al.label}</span>
                    </button>
                  ))}
                </div>
              </div>
            )}

            {activePopup === 'emoji' && (
              <div className="rounded-xl border border-brand-amber/70 bg-[#10141C]/90 p-2.5">
                <div className="mb-1.5 flex items-center justify-between text-[10.5px] font-bold text-brand-amber">
                  <span>تفاعل سريع</span>
                  <button type="button" onClick={() => setActivePopup('none')} className="text-[#FF5252]">
                    <X className="h-3.5 w-3.5" />
                  </button>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {['كفو', 'عاش', 'احذر', 'جاهز', 'انطلق', 'شكراً'].map((tag) => (
                    <button
                      key={tag}
                      type="button"
                      onClick={() => {
                        setActivePopup('none');
                        showBanner(`${tag} • أنت`);
                      }}
                      className="rounded-full border border-white/10 bg-[#1B222D] px-2.5 py-1 text-[11px] font-bold text-white hover:border-brand-amber"
                    >
                      {tag}
                    </button>
                  ))}
                </div>
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
