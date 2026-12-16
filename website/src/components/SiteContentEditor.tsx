import React, { useEffect, useState } from 'react';
import { Check, RotateCcw, Save, Sparkles } from 'lucide-react';
import {
  DEFAULT_SITE_CONTENT,
  SITE_CONTENT_DOC_URL,
  SiteContent,
  fetchLiveSiteContent,
} from '../data/micGameData';

interface SiteContentEditorProps {
  ensureIdToken: () => Promise<string | null>;
}

export default function SiteContentEditor({ ensureIdToken }: SiteContentEditorProps) {
  const [content, setContent] = useState<SiteContent>(DEFAULT_SITE_CONTENT);
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [statusMsg, setStatusMsg] = useState<{ ok: boolean; text: string } | null>(null);

  useEffect(() => {
    let active = true;
    fetchLiveSiteContent().then((loaded) => {
      if (active) {
        setContent(loaded);
        setLoading(false);
      }
    });
    return () => {
      active = false;
    };
  }, []);

  const updateField = <K extends keyof SiteContent>(key: K, val: SiteContent[K]) => {
    setContent((prev) => ({ ...prev, [key]: val }));
  };

  const handleSave = async () => {
    setSaving(true);
    setStatusMsg(null);
    try {
      const token = await ensureIdToken();
      if (!token) {
        setStatusMsg({ ok: false, text: 'انتهت جلسة الدخول — سجل الدخول مرة أخرى.' });
        return;
      }
      const payloadJson = JSON.stringify(content);
      const res = await fetch(SITE_CONTENT_DOC_URL, {
        method: 'PATCH',
        headers: {
          Authorization: `Bearer ${token}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          fields: {
            payloadJson: { stringValue: payloadJson },
            updatedAt: { integerValue: String(Date.now()) },
          },
        }),
      });
      if (!res.ok) {
        const err = await res.json().catch(() => ({}));
        throw new Error(err?.error?.message || `HTTP ${res.status}`);
      }
      setStatusMsg({
        ok: true,
        text: 'تم حفظ التعديلات ونشرها مباشرة على الموقع الرسمي لجميع الزوار!',
      });
    } catch (e: any) {
      setStatusMsg({ ok: false, text: e?.message || 'تعذر حفظ النصوص في قاعدة البيانات' });
    } finally {
      setSaving(false);
    }
  };

  const handleReset = () => {
    setContent(DEFAULT_SITE_CONTENT);
    setStatusMsg({
      ok: true,
      text: 'تمت استعادة النصوص الافتراضية في المحرر — اضغط «حفظ ونشر على الموقع» لتطبيقها.',
    });
  };

  if (loading) {
    return (
      <div className="rounded-2xl border border-white/10 bg-[#141923] p-8 text-center text-sm text-slate-400">
        جاري تحميل نصوص الموقع الحالية...
      </div>
    );
  }

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-brand-amber/30 bg-[#141923] p-5">
        <div>
          <h2 className="flex items-center gap-2 text-base font-bold text-white">
            <Sparkles className="h-4 w-4 text-brand-amber" />
            <span>محرر نصوص الموقع المباشر</span>
          </h2>
          <p className="mt-1 text-xs text-slate-400">
            عدّل أي نص في الصفحة الرئيسية واضغط حفظ ليظهر فوراً لجميع الزوار بدون إعادة بناء.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2.5">
          <button
            type="button"
            onClick={handleReset}
            className="inline-flex items-center gap-1.5 rounded-xl border border-white/10 bg-[#0E1117] px-4 py-2.5 text-xs font-bold text-slate-300 hover:border-white/25"
          >
            <RotateCcw className="h-3.5 w-3.5" />
            <span>استعادة الافتراضي</span>
          </button>
          <button
            type="button"
            disabled={saving}
            onClick={handleSave}
            className="inline-flex items-center gap-1.5 rounded-xl bg-brand-amber px-5 py-2.5 text-xs font-bold text-[#0E1117] shadow-glow disabled:opacity-60"
          >
            {saving ? <Save className="h-3.5 w-3.5 animate-pulse" /> : <Check className="h-3.5 w-3.5" />}
            <span>{saving ? 'جاري الحفظ...' : 'حفظ ونشر على الموقع'}</span>
          </button>
        </div>
      </div>

      {statusMsg && (
        <div
          className={`rounded-2xl border px-4 py-3 text-xs font-semibold ${
            statusMsg.ok
              ? 'border-brand-emerald/40 bg-brand-emerald/10 text-brand-emerald'
              : 'border-red-500/40 bg-red-500/10 text-red-300'
          }`}
        >
          {statusMsg.text}
        </div>
      )}

      {/* 1. Hero & Navbar */}
      <EditorSection title="1. شريط التنقل والواجهة الرئيسية (Hero)">
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="زر التحميل العلوي" value={content.navCta} onChange={(v) => updateField('navCta', v)} />
          <Field label="شارة الإصدار" value={content.heroBadge} onChange={(v) => updateField('heroBadge', v)} />
          <Field label="بداية العنوان الرئيسي" value={content.heroTitlePrefix} onChange={(v) => updateField('heroTitlePrefix', v)} />
          <Field label="الكلمة المميزة بالعنوان" value={content.heroTitleHighlight} onChange={(v) => updateField('heroTitleHighlight', v)} />
          <Field label="تكملة العنوان الرئيسي" value={content.heroTitleSuffix} onChange={(v) => updateField('heroTitleSuffix', v)} />
          <Field label="نص زر التحميل الأساسي" value={content.heroPrimaryBtn} onChange={(v) => updateField('heroPrimaryBtn', v)} />
          <Field label="نص الزر الثانوي" value={content.heroSecondaryBtn} onChange={(v) => updateField('heroSecondaryBtn', v)} />
          <Field label="نقطة الثقة 1" value={content.heroTrust1} onChange={(v) => updateField('heroTrust1', v)} />
          <Field label="نقطة الثقة 2" value={content.heroTrust2} onChange={(v) => updateField('heroTrust2', v)} />
        </div>
        <TextAreaField label="الوصف الرئيسي أسفل العنوان" value={content.heroSubtitle} onChange={(v) => updateField('heroSubtitle', v)} />
      </EditorSection>

      {/* 2. Core Pillars */}
      <EditorSection title="2. بطاقات المميزات الرئيسية (4 بطاقات)">
        <div className="grid gap-4 sm:grid-cols-2">
          {content.pillars.map((item, idx) => (
            <div key={idx} className="space-y-2.5 rounded-xl border border-white/10 bg-[#0E1117] p-4">
              <div className="text-xs font-bold text-brand-amber">البطاقة #{idx + 1}</div>
              <Field
                label="العنوان"
                value={item.title}
                onChange={(v) => {
                  const next = [...content.pillars];
                  next[idx] = { ...item, title: v };
                  updateField('pillars', next);
                }}
              />
              <TextAreaField
                label="الوصف"
                value={item.desc}
                onChange={(v) => {
                  const next = [...content.pillars];
                  next[idx] = { ...item, desc: v };
                  updateField('pillars', next);
                }}
              />
            </div>
          ))}
        </div>
      </EditorSection>

      {/* 3. Showcase Tabs */}
      <EditorSection title="3. قسم استعراض النظام والتبويبات">
        <div className="grid gap-4 sm:grid-cols-2">
          <Field
            label="بداية عنوان القسم"
            value={content.showcaseHeadingPrefix}
            onChange={(v) => updateField('showcaseHeadingPrefix', v)}
          />
          <Field
            label="الجزء المميز بالعنوان"
            value={content.showcaseHeadingHighlight}
            onChange={(v) => updateField('showcaseHeadingHighlight', v)}
          />
        </div>
        <Field
          label="الوصف الفرعي للقسم"
          value={content.showcaseSubheading}
          onChange={(v) => updateField('showcaseSubheading', v)}
        />
        <div className="grid gap-4 md:grid-cols-2">
          {content.showcaseTabs.map((tab, idx) => (
            <div key={tab.id} className="space-y-2.5 rounded-xl border border-white/10 bg-[#0E1117] p-4">
              <div className="text-xs font-bold text-brand-cyan">تبويب #{idx + 1}</div>
              <Field
                label="اسم التبويب"
                value={tab.label}
                onChange={(v) => {
                  const next = [...content.showcaseTabs];
                  next[idx] = { ...tab, label: v };
                  updateField('showcaseTabs', next);
                }}
              />
              <Field
                label="العنوان"
                value={tab.title}
                onChange={(v) => {
                  const next = [...content.showcaseTabs];
                  next[idx] = { ...tab, title: v };
                  updateField('showcaseTabs', next);
                }}
              />
              <TextAreaField
                label="الوصف"
                value={tab.desc}
                onChange={(v) => {
                  const next = [...content.showcaseTabs];
                  next[idx] = { ...tab, desc: v };
                  updateField('showcaseTabs', next);
                }}
              />
              <TextAreaField
                label="النقاط (سطر لكل نقطة)"
                value={tab.bullets.join('\n')}
                onChange={(v) => {
                  const next = [...content.showcaseTabs];
                  next[idx] = { ...tab, bullets: v.split('\n').map((s) => s.trim()).filter(Boolean) };
                  updateField('showcaseTabs', next);
                }}
              />
            </div>
          ))}
        </div>
      </EditorSection>

      {/* 4. Games & Steps */}
      <EditorSection title="4. الألعاب المدعومة وخطوات البدء">
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="عنوان قسم الألعاب" value={content.gamesHeading} onChange={(v) => updateField('gamesHeading', v)} />
          <Field label="وصف قسم الألعاب" value={content.gamesSubheading} onChange={(v) => updateField('gamesSubheading', v)} />
        </div>
        <div className="grid gap-3 sm:grid-cols-3">
          {content.supportedGames.map((g, idx) => (
            <div key={idx} className="space-y-2 rounded-xl border border-white/10 bg-[#0E1117] p-3">
              <Field
                label={`اللعبة #${idx + 1}`}
                value={g.name}
                onChange={(v) => {
                  const next = [...content.supportedGames];
                  next[idx] = { ...g, name: v };
                  updateField('supportedGames', next);
                }}
              />
              <Field
                label="التصنيف"
                value={g.genre}
                onChange={(v) => {
                  const next = [...content.supportedGames];
                  next[idx] = { ...g, genre: v };
                  updateField('supportedGames', next);
                }}
              />
            </div>
          ))}
        </div>

        <div className="mt-4 grid gap-4 sm:grid-cols-2">
          <Field
            label="بداية عنوان الخطوات"
            value={content.stepsHeadingPrefix}
            onChange={(v) => updateField('stepsHeadingPrefix', v)}
          />
          <Field
            label="الجزء المميز بعنوان الخطوات"
            value={content.stepsHeadingHighlight}
            onChange={(v) => updateField('stepsHeadingHighlight', v)}
          />
        </div>
        <div className="grid gap-3 sm:grid-cols-2">
          {content.howItWorks.map((st, idx) => (
            <div key={st.step} className="space-y-2 rounded-xl border border-white/10 bg-[#0E1117] p-3">
              <div className="text-xs font-bold text-brand-emerald">خطوة {st.step}</div>
              <Field
                label="العنوان"
                value={st.title}
                onChange={(v) => {
                  const next = [...content.howItWorks];
                  next[idx] = { ...st, title: v };
                  updateField('howItWorks', next);
                }}
              />
              <Field
                label="الوصف"
                value={st.desc}
                onChange={(v) => {
                  const next = [...content.howItWorks];
                  next[idx] = { ...st, desc: v };
                  updateField('howItWorks', next);
                }}
              />
            </div>
          ))}
        </div>
      </EditorSection>

      {/* 5. Specs & FAQs */}
      <EditorSection title="5. المواصفات والأسئلة الشائعة">
        <Field label="عنوان جدول المواصفات" value={content.specsHeading} onChange={(v) => updateField('specsHeading', v)} />
        <div className="grid gap-3 sm:grid-cols-2">
          {content.specs.map((sp, idx) => (
            <div key={idx} className="grid grid-cols-2 gap-2 rounded-xl border border-white/10 bg-[#0E1117] p-3">
              <Field
                label="البند"
                value={sp.label}
                onChange={(v) => {
                  const next = [...content.specs];
                  next[idx] = { ...sp, label: v };
                  updateField('specs', next);
                }}
              />
              <Field
                label="القيمة"
                value={sp.value}
                onChange={(v) => {
                  const next = [...content.specs];
                  next[idx] = { ...sp, value: v };
                  updateField('specs', next);
                }}
              />
            </div>
          ))}
        </div>

        <Field label="عنوان الأسئلة الشائعة" value={content.faqHeading} onChange={(v) => updateField('faqHeading', v)} />
        <div className="grid gap-3 sm:grid-cols-2">
          {content.faqs.map((f, idx) => (
            <div key={idx} className="space-y-2 rounded-xl border border-white/10 bg-[#0E1117] p-3">
              <Field
                label={`السؤال #${idx + 1}`}
                value={f.q}
                onChange={(v) => {
                  const next = [...content.faqs];
                  next[idx] = { ...f, q: v };
                  updateField('faqs', next);
                }}
              />
              <TextAreaField
                label="الإجابة"
                value={f.a}
                onChange={(v) => {
                  const next = [...content.faqs];
                  next[idx] = { ...f, a: v };
                  updateField('faqs', next);
                }}
              />
            </div>
          ))}
        </div>
      </EditorSection>

      {/* 6. Closing CTA & Footer */}
      <EditorSection title="6. الدعوة للتحميل الختامية والفوتر">
        <div className="grid gap-4 sm:grid-cols-2">
          <Field label="شارة الختام" value={content.ctaBadge} onChange={(v) => updateField('ctaBadge', v)} />
          <Field label="بداية عنوان الختام" value={content.ctaTitlePrefix} onChange={(v) => updateField('ctaTitlePrefix', v)} />
          <Field label="الكلمة المميزة بالختام" value={content.ctaTitleHighlight} onChange={(v) => updateField('ctaTitleHighlight', v)} />
          <Field label="تكملة عنوان الختام" value={content.ctaTitleSuffix} onChange={(v) => updateField('ctaTitleSuffix', v)} />
          <Field label="نص زر التحميل الختامي" value={content.ctaButtonText} onChange={(v) => updateField('ctaButtonText', v)} />
          <Field label="شارة المتجر الثانوي" value={content.ctaSecondaryBadge} onChange={(v) => updateField('ctaSecondaryBadge', v)} />
          <Field label="نص حقوق الفوتر" value={content.footerCopyright} onChange={(v) => updateField('footerCopyright', v)} />
        </div>
        <TextAreaField label="الوصف الختامي" value={content.ctaSubtitle} onChange={(v) => updateField('ctaSubtitle', v)} />
      </EditorSection>
    </div>
  );
}

function EditorSection({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <section className="space-y-4 rounded-2xl border border-white/10 bg-[#141923] p-5">
      <h3 className="text-sm font-bold text-brand-amber">{title}</h3>
      {children}
    </section>
  );
}

function Field({ label, value, onChange }: { label: string; value: string; onChange: (v: string) => void }) {
  return (
    <div>
      <label className="mb-1 block text-[11px] font-semibold text-slate-400">{label}</label>
      <input
        type="text"
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className="w-full rounded-xl border border-white/10 bg-[#0E1117] px-3 py-2 text-xs text-white outline-none focus:border-brand-amber"
      />
    </div>
  );
}

function TextAreaField({ label, value, onChange }: { label: string; value: string; onChange: (v: string) => void }) {
  return (
    <div>
      <label className="mb-1 block text-[11px] font-semibold text-slate-400">{label}</label>
      <textarea
        rows={2}
        value={value}
        onChange={(e) => onChange(e.target.value)}
        className="w-full rounded-xl border border-white/10 bg-[#0E1117] px-3 py-2 text-xs leading-relaxed text-white outline-none focus:border-brand-amber"
      />
    </div>
  );
}
