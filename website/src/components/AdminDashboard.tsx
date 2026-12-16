import React, { useCallback, useEffect, useState } from 'react';
import {
  Lock,
  RefreshCw,
  LogOut,
  Smartphone,
  Users,
  Radio,
  Activity,
  Mic,
  ArrowRight,
  Clock,
  FileEdit,
  BarChart3,
} from 'lucide-react';
import SiteContentEditor from './SiteContentEditor';

const PROJECT_ID = 'mic-game-stats-2026';
const API_KEY = 'AIzaSyBN29nsd-yv9DWAiCbJighbTXb650gf7VQ';
const FIRESTORE_BASE = `https://firestore.googleapis.com/v1/projects/${PROJECT_ID}/databases/(default)/documents`;
const ACTIVE_TTL_MS = 150_000;

interface InstallDoc {
  uid: string;
  deviceModel: string;
  androidSdk: number;
  appVersion: string;
  lastNickname: string;
  firstSeenAt: number;
  lastSeenAt: number;
}

interface ActiveMember {
  uid: string;
  room: string;
  name: string;
  deviceModel: string;
  appVersion: string;
  joinedAt: number;
  lastSeenAt: number;
}

interface RoomGroup {
  room: string;
  members: ActiveMember[];
}

function readStr(fields: any, key: string): string {
  return fields?.[key]?.stringValue ?? '';
}

function readInt(fields: any, key: string): number {
  const raw = fields?.[key]?.integerValue ?? '0';
  return Number(raw) || 0;
}

function formatAgo(ms: number): string {
  if (!ms) return '—';
  const sec = Math.max(0, Math.floor((Date.now() - ms) / 1000));
  if (sec < 60) return `منذ ${sec} ث`;
  const min = Math.floor(sec / 60);
  if (min < 60) return `منذ ${min} د`;
  const hrs = Math.floor(min / 60);
  if (hrs < 24) return `منذ ${hrs} س`;
  const days = Math.floor(hrs / 24);
  return `منذ ${days} يوم`;
}

export default function AdminDashboard() {
  const [email, setEmail] = useState(
    () => localStorage.getItem('mg_admin_email') || 'abdelwahab115012@gmail.com'
  );
  const [password, setPassword] = useState('');
  const [authLoading, setAuthLoading] = useState(false);
  const [authError, setAuthError] = useState('');
  const [loggedIn, setLoggedIn] = useState(
    () => Boolean(localStorage.getItem('mg_admin_refresh'))
  );

  const [loadingData, setLoadingData] = useState(false);
  const [dataError, setDataError] = useState('');
  const [installs, setInstalls] = useState<InstallDoc[]>([]);
  const [activeToday, setActiveToday] = useState(0);
  const [activeRooms, setActiveRooms] = useState<RoomGroup[]>([]);
  const [activeUsersNow, setActiveUsersNow] = useState(0);
  const [lastUpdated, setLastUpdated] = useState<string>('');
  const [adminTab, setAdminTab] = useState<'stats' | 'editor'>('stats');

  const ensureIdToken = useCallback(async (): Promise<string | null> => {
    const cached = localStorage.getItem('mg_admin_token');
    const exp = Number(localStorage.getItem('mg_admin_exp') || '0');
    if (cached && Date.now() < exp) return cached;

    const refresh = localStorage.getItem('mg_admin_refresh');
    if (!refresh) return null;

    const res = await fetch(`https://securetoken.googleapis.com/v1/token?key=${API_KEY}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: `grant_type=refresh_token&refresh_token=${encodeURIComponent(refresh)}`,
    });
    if (!res.ok) return null;
    const data = await res.json();
    if (!data.id_token) return null;
    localStorage.setItem('mg_admin_token', data.id_token);
    if (data.refresh_token) localStorage.setItem('mg_admin_refresh', data.refresh_token);
    localStorage.setItem('mg_admin_exp', String(Date.now() + 3300_000));
    return data.id_token;
  }, []);

  const fetchCollection = async (collection: string, token: string): Promise<any[] | null> => {
    const out: any[] = [];
    let pageToken = '';
    while (true) {
      const url = `${FIRESTORE_BASE}/${collection}?pageSize=300${
        pageToken ? `&pageToken=${encodeURIComponent(pageToken)}` : ''
      }`;
      const res = await fetch(url, {
        headers: { Authorization: `Bearer ${token}` },
      });
      if (!res.ok) return null;
      const json = await res.json();
      if (Array.isArray(json.documents)) out.push(...json.documents);
      if (!json.nextPageToken) return out;
      pageToken = json.nextPageToken;
    }
  };

  const loadDashboard = useCallback(async () => {
    setLoadingData(true);
    setDataError('');
    try {
      const token = await ensureIdToken();
      if (!token) {
        setLoggedIn(false);
        return;
      }

      const [installDocs, sessionDocs] = await Promise.all([
        fetchCollection('installs', token),
        fetchCollection('active_sessions', token),
      ]);

      if (!installDocs) {
        setDataError('هذا الحساب لا يملك صلاحية المدير.');
        return;
      }

      const now = Date.now();
      const dayAgo = now - 86_400_000;
      const activeCutoff = now - ACTIVE_TTL_MS;

      const parsedInstalls: InstallDoc[] = installDocs
        .map((d) => {
          const f = d.fields || {};
          return {
            uid: readStr(f, 'uid'),
            deviceModel: readStr(f, 'deviceModel') || 'Android',
            androidSdk: readInt(f, 'androidSdk'),
            appVersion: readStr(f, 'appVersion') || '-',
            lastNickname: readStr(f, 'lastNickname') || 'لاعب',
            firstSeenAt: readInt(f, 'firstSeenAt'),
            lastSeenAt: readInt(f, 'lastSeenAt'),
          };
        })
        .sort((a, b) => b.lastSeenAt - a.lastSeenAt);

      setInstalls(parsedInstalls);
      setActiveToday(parsedInstalls.filter((i) => i.lastSeenAt >= dayAgo).length);

      const roomsMap = new Map<string, ActiveMember[]>();
      let onlineCount = 0;

      for (const doc of sessionDocs || []) {
        const f = doc.fields || {};
        const lastSeenAt = readInt(f, 'lastSeenAt');
        if (lastSeenAt < activeCutoff) continue;
        const room = readStr(f, 'room') || '----';
        const member: ActiveMember = {
          uid: readStr(f, 'uid'),
          room,
          name: readStr(f, 'name') || 'لاعب',
          deviceModel: readStr(f, 'deviceModel') || 'Android',
          appVersion: readStr(f, 'appVersion') || '-',
          joinedAt: readInt(f, 'joinedAt'),
          lastSeenAt,
        };
        const list = roomsMap.get(room) || [];
        list.push(member);
        roomsMap.set(room, list);
        onlineCount++;
      }

      const grouped: RoomGroup[] = Array.from(roomsMap.entries())
        .map(([room, members]) => ({
          room,
          members: members.sort((a, b) => a.name.localeCompare(b.name)),
        }))
        .sort((a, b) => b.members.length - a.members.length);

      setActiveRooms(grouped);
      setActiveUsersNow(onlineCount);
      setLastUpdated(new Date().toLocaleTimeString('ar-EG'));
    } catch {
      setDataError('تعذر الاتصال بخادم البيانات.');
    } finally {
      setLoadingData(false);
    }
  }, [ensureIdToken]);

  useEffect(() => {
    if (!loggedIn) return;
    loadDashboard();
    const timer = setInterval(loadDashboard, 15000);
    return () => clearInterval(timer);
  }, [loggedIn, loadDashboard]);

  const handleLogin = async (e: React.FormEvent) => {
    e.preventDefault();
    setAuthLoading(true);
    setAuthError('');
    try {
      const res = await fetch(
        `https://identitytoolkit.googleapis.com/v1/accounts:signInWithPassword?key=${API_KEY}`,
        {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ email: email.trim(), password, returnSecureToken: true }),
        }
      );
      const data = await res.json();
      if (!res.ok) {
        setAuthError(data?.error?.message || 'بيانات الدخول غير صحيحة');
        return;
      }
      localStorage.setItem('mg_admin_email', email.trim());
      localStorage.setItem('mg_admin_token', data.idToken);
      localStorage.setItem('mg_admin_refresh', data.refreshToken);
      localStorage.setItem('mg_admin_exp', String(Date.now() + 3300_000));
      setPassword('');
      setLoggedIn(true);
    } catch {
      setAuthError('تعذر الاتصال بخدمة المصادقة');
    } finally {
      setAuthLoading(false);
    }
  };

  const handleLogout = () => {
    localStorage.removeItem('mg_admin_token');
    localStorage.removeItem('mg_admin_refresh');
    localStorage.removeItem('mg_admin_exp');
    setLoggedIn(false);
  };

  if (!loggedIn) {
    return (
      <div className="flex min-h-screen items-center justify-center bg-[#0B0E14] px-4 text-white">
        <div className="w-full max-w-md rounded-3xl border border-white/10 bg-[#141923] p-7 shadow-elevated">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-2.5">
              <span className="flex h-10 w-10 items-center justify-center rounded-xl bg-brand-amber text-[#0E1117]">
                <Lock className="h-5 w-5" />
              </span>
              <div>
                <h1 className="text-lg font-bold">لوحة إدارة Mic Game</h1>
                <p className="text-xs text-slate-400">دخول خاص بالمدير فقط</p>
              </div>
            </div>
            <a href="/" className="text-xs text-brand-cyan hover:underline">
              الموقع
            </a>
          </div>

          <form onSubmit={handleLogin} className="mt-6 space-y-4">
            <div>
              <label className="mb-1.5 block text-xs font-semibold text-slate-300">
                البريد الإلكتروني
              </label>
              <input
                type="email"
                dir="ltr"
                required
                value={email}
                onChange={(e) => setEmail(e.target.value)}
                className="w-full rounded-xl border border-white/10 bg-[#0E1117] px-4 py-3 text-sm text-white outline-none focus:border-brand-amber"
              />
            </div>

            <div>
              <label className="mb-1.5 block text-xs font-semibold text-slate-300">
                كلمة المرور
              </label>
              <input
                type="password"
                dir="ltr"
                required
                value={password}
                onChange={(e) => setPassword(e.target.value)}
                placeholder="••••••••••••"
                className="w-full rounded-xl border border-white/10 bg-[#0E1117] px-4 py-3 text-sm text-white outline-none focus:border-brand-amber"
              />
            </div>

            {authError && (
              <div className="rounded-xl border border-red-500/30 bg-red-500/10 px-3.5 py-2.5 text-xs text-red-300">
                {authError}
              </div>
            )}

            <button
              type="submit"
              disabled={authLoading}
              className="w-full rounded-xl bg-brand-amber py-3.5 text-sm font-bold text-[#0E1117] shadow-glow transition-opacity disabled:opacity-60"
            >
              {authLoading ? 'جاري التحقق...' : 'دخول إلى لوحة الإحصائيات'}
            </button>
          </form>
        </div>
      </div>
    );
  }

  return (
    <div className="min-h-screen bg-[#0B0E14] text-white">
      <header className="border-b border-white/10 bg-[#0E1117]">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-4 sm:px-6">
          <div className="flex items-center gap-3">
            <span className="flex h-9 w-9 items-center justify-center rounded-xl bg-brand-amber text-[#0E1117]">
              <Mic className="h-5 w-5" />
            </span>
            <div>
              <h1 className="text-lg font-bold">لوحة تحكم Mic Game</h1>
              <p className="text-[11px] text-slate-400">
                تحديث تلقائي كل 15 ثانية {lastUpdated ? `• آخر تحديث: ${lastUpdated}` : ''}
              </p>
            </div>
          </div>

          <div className="flex items-center gap-2.5">
            <button
              type="button"
              onClick={loadDashboard}
              disabled={loadingData}
              className="inline-flex items-center gap-1.5 rounded-xl border border-white/10 bg-[#141923] px-3.5 py-2 text-xs font-bold text-brand-cyan hover:border-brand-cyan/40"
            >
              <RefreshCw className={`h-3.5 w-3.5 ${loadingData ? 'animate-spin' : ''}`} />
              <span>تحديث</span>
            </button>
            <a
              href="/"
              className="inline-flex items-center gap-1.5 rounded-xl border border-white/10 bg-[#141923] px-3.5 py-2 text-xs font-semibold text-slate-300"
            >
              <ArrowRight className="h-3.5 w-3.5" />
              <span>الموقع</span>
            </a>
            <button
              type="button"
              onClick={handleLogout}
              className="inline-flex items-center gap-1.5 rounded-xl border border-red-500/25 bg-red-500/10 px-3.5 py-2 text-xs font-bold text-red-300"
            >
              <LogOut className="h-3.5 w-3.5" />
              <span>خروج</span>
            </button>
          </div>
        </div>
      </header>

      <main className="mx-auto max-w-6xl space-y-6 px-4 py-7 sm:px-6">
        <div className="flex flex-wrap items-center gap-2.5">
          <button
            type="button"
            onClick={() => setAdminTab('stats')}
            className={`inline-flex items-center gap-2 rounded-xl px-4 py-2.5 text-xs font-bold transition-all ${
              adminTab === 'stats'
                ? 'bg-brand-amber text-[#0E1117] shadow-glow'
                : 'border border-white/10 bg-[#141923] text-slate-300 hover:border-white/25'
            }`}
          >
            <BarChart3 className="h-4 w-4" />
            <span>الإحصائيات والغرف المباشرة</span>
          </button>
          <button
            type="button"
            onClick={() => setAdminTab('editor')}
            className={`inline-flex items-center gap-2 rounded-xl px-4 py-2.5 text-xs font-bold transition-all ${
              adminTab === 'editor'
                ? 'bg-brand-cyan text-[#0E1117] shadow-glow'
                : 'border border-white/10 bg-[#141923] text-slate-300 hover:border-white/25'
            }`}
          >
            <FileEdit className="h-4 w-4" />
            <span>محرر نصوص الموقع المباشر</span>
          </button>
        </div>

        {adminTab === 'editor' ? (
          <SiteContentEditor ensureIdToken={ensureIdToken} />
        ) : (
          <>
            {dataError && (
              <div className="rounded-2xl border border-red-500/30 bg-red-500/10 p-4 text-sm text-red-300">
                {dataError}
              </div>
            )}

        {/* KPI Grid */}
        <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
          <div className="rounded-2xl border border-white/10 bg-[#141923] p-5">
            <div className="flex items-center justify-between text-xs text-slate-400">
              <span>إجمالي الهواتف المثبّتة</span>
              <Smartphone className="h-4 w-4 text-brand-amber" />
            </div>
            <div className="mt-3 text-3xl font-bold text-white">{installs.length}</div>
          </div>

          <div className="rounded-2xl border border-white/10 bg-[#141923] p-5">
            <div className="flex items-center justify-between text-xs text-slate-400">
              <span>النشطون خلال 24 ساعة</span>
              <Activity className="h-4 w-4 text-brand-cyan" />
            </div>
            <div className="mt-3 text-3xl font-bold text-brand-cyan">{activeToday}</div>
          </div>

          <div className="rounded-2xl border border-white/10 bg-[#141923] p-5">
            <div className="flex items-center justify-between text-xs text-slate-400">
              <span>المتصلون الآن</span>
              <Users className="h-4 w-4 text-brand-emerald" />
            </div>
            <div className="mt-3 text-3xl font-bold text-brand-emerald">{activeUsersNow}</div>
          </div>

          <div className="rounded-2xl border border-white/10 bg-[#141923] p-5">
            <div className="flex items-center justify-between text-xs text-slate-400">
              <span>الغرف النشطة حالياً</span>
              <Radio className="h-4 w-4 text-brand-amber" />
            </div>
            <div className="mt-3 text-3xl font-bold text-brand-amber">{activeRooms.length}</div>
          </div>
        </div>

        {/* Live Rooms */}
        <section className="rounded-3xl border border-white/10 bg-[#141923] p-6">
          <h2 className="text-lg font-bold text-white">الغرف النشطة الآن ({activeRooms.length})</h2>

          {activeRooms.length === 0 ? (
            <p className="mt-4 text-sm text-slate-400">لا توجد غرف متصلة في هذه اللحظة.</p>
          ) : (
            <div className="mt-4 grid gap-4 md:grid-cols-2">
              {activeRooms.map((rg) => (
                <div
                  key={rg.room}
                  className="rounded-2xl border border-white/10 bg-[#0E1117] p-4"
                >
                  <div className="flex items-center justify-between border-b border-white/5 pb-2.5">
                    <span dir="ltr" className="font-mono text-base font-bold text-brand-amber">
                      Room #{rg.room}
                    </span>
                    <span className="rounded-full bg-brand-emerald/15 px-2.5 py-0.5 text-xs font-bold text-brand-emerald">
                      {rg.members.length} متصل
                    </span>
                  </div>
                  <ul className="mt-3 space-y-2 text-xs">
                    {rg.members.map((m) => (
                      <li
                        key={m.uid}
                        className="flex items-center justify-between gap-2 rounded-xl bg-[#141923] px-3 py-2"
                      >
                        <div className="flex items-center gap-2">
                          <span className="h-2 w-2 rounded-full bg-brand-emerald" />
                          <span className="font-bold text-white">{m.name}</span>
                        </div>
                        <span className="text-slate-400">
                          {m.deviceModel} • v{m.appVersion}
                        </span>
                      </li>
                    ))}
                  </ul>
                </div>
              ))}
            </div>
          )}
        </section>

        {/* Registered Phones Table */}
        <section className="overflow-hidden rounded-3xl border border-white/10 bg-[#141923]">
          <div className="border-b border-white/10 px-6 py-4">
            <h2 className="text-lg font-bold text-white">
              أحدث الهواتف المثبّت عليها التطبيق (آخر {Math.min(installs.length, 40)})
            </h2>
          </div>
          <div className="overflow-x-auto">
            <table className="w-full text-right text-xs">
              <thead className="bg-[#0E1117] text-slate-400">
                <tr>
                  <th className="px-5 py-3 font-semibold">الاسم</th>
                  <th className="px-5 py-3 font-semibold">الهاتف</th>
                  <th className="px-5 py-3 font-semibold">الإصدار</th>
                  <th className="px-5 py-3 font-semibold">Android API</th>
                  <th className="px-5 py-3 font-semibold">آخر ظهور</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-white/5">
                {installs.slice(0, 40).map((d) => (
                  <tr key={d.uid} className="hover:bg-white/[0.02]">
                    <td className="px-5 py-3 font-bold text-white">{d.lastNickname}</td>
                    <td className="px-5 py-3 text-slate-300">{d.deviceModel}</td>
                    <td className="px-5 py-3 text-brand-cyan">v{d.appVersion}</td>
                    <td className="px-5 py-3 text-slate-400">API {d.androidSdk}</td>
                    <td className="px-5 py-3 text-slate-400">
                      <span className="inline-flex items-center gap-1">
                        <Clock className="h-3 w-3" /> {formatAgo(d.lastSeenAt)}
                      </span>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </section>
          </>
        )}
      </main>
    </div>
  );
}
