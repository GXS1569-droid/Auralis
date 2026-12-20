import { useMemo, useState } from 'react';
import {
  AlertCircle,
  Check,
  CheckCircle2,
  Copy,
  FileCode2,
  HelpCircle,
  Search,
  XCircle,
} from 'lucide-react';
import {
  AUDIT_CHECKS,
  AUDIT_META,
  type AuditStatus,
  CONFIG_ENTRIES,
  type ConfigEntry,
  EXACT_BLOCKERS,
  NEXT_TASKS,
  ORIGINAL_FILES,
  buildMarkdownReport,
} from './auditData';

type ActiveTab = 'overview' | 'audit' | 'configuration' | 'files';

const STATUS_LABEL: Record<AuditStatus, string> = {
  blocked: 'Blocked',
  missing: 'Missing',
  present: 'Present',
  unverified: 'Unverified',
};

const STATUS_STYLE: Record<AuditStatus, string> = {
  blocked: 'text-red-700',
  missing: 'text-amber-700',
  present: 'text-emerald-700',
  unverified: 'text-slate-600',
};

function StatusIcon({ status }: { status: AuditStatus }) {
  if (status === 'present') {
    return <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-600" aria-hidden="true" />;
  }
  if (status === 'blocked') {
    return <XCircle className="h-4 w-4 shrink-0 text-red-600" aria-hidden="true" />;
  }
  if (status === 'missing') {
    return <AlertCircle className="h-4 w-4 shrink-0 text-amber-600" aria-hidden="true" />;
  }
  return <HelpCircle className="h-4 w-4 shrink-0 text-slate-500" aria-hidden="true" />;
}

export default function App() {
  const [activeTab, setActiveTab] = useState<ActiveTab>('overview');
  const [auditFilter, setAuditFilter] = useState<'all' | AuditStatus>('all');
  const [configCategory, setConfigCategory] = useState<'All' | ConfigEntry['category']>('All');
  const [configQuery, setConfigQuery] = useState('');
  const [selectedFilePath, setSelectedFilePath] = useState(ORIGINAL_FILES[0].path);
  const [copied, setCopied] = useState(false);

  const counts = useMemo(() => {
    return {
      total: AUDIT_CHECKS.length,
      blocked: AUDIT_CHECKS.filter((c) => c.status === 'blocked').length,
      missing: AUDIT_CHECKS.filter((c) => c.status === 'missing').length,
      present: AUDIT_CHECKS.filter((c) => c.status === 'present').length,
      unverified: AUDIT_CHECKS.filter((c) => c.status === 'unverified').length,
    };
  }, []);

  const filteredChecks = useMemo(() => {
    if (auditFilter === 'all') return AUDIT_CHECKS;
    return AUDIT_CHECKS.filter((c) => c.status === auditFilter);
  }, [auditFilter]);

  const filteredConfig = useMemo(() => {
    const q = configQuery.trim().toLowerCase();
    return CONFIG_ENTRIES.filter((entry) => {
      const matchesCategory = configCategory === 'All' || entry.category === configCategory;
      const matchesQuery =
        !q ||
        entry.key.toLowerCase().includes(q) ||
        entry.value.toLowerCase().includes(q) ||
        entry.source.toLowerCase().includes(q);
      return matchesCategory && matchesQuery;
    });
  }, [configCategory, configQuery]);

  const selectedFile = useMemo(
    () => ORIGINAL_FILES.find((f) => f.path === selectedFilePath) ?? ORIGINAL_FILES[0],
    [selectedFilePath],
  );

  const handleCopyReport = async () => {
    try {
      await navigator.clipboard.writeText(buildMarkdownReport());
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1800);
    } catch {
      setCopied(false);
    }
  };

  return (
    <div className="min-h-screen bg-slate-50 text-slate-900">
      <header className="sticky top-0 z-10 border-b border-slate-200 bg-white">
        <div className="mx-auto flex max-w-6xl items-center justify-between gap-8 px-6 py-4">
          <button
            type="button"
            onClick={() => setActiveTab('overview')}
            className="shrink-0 whitespace-nowrap text-lg font-bold tracking-tight text-slate-900 focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-slate-900"
          >
            AURALIS
          </button>

          <nav
            aria-label="Primary sections"
            className="flex items-center gap-6 overflow-x-auto text-sm font-medium"
          >
            {(
              [
                ['overview', 'Overview'],
                ['audit', 'Audit Report'],
                ['configuration', 'Configuration'],
                ['files', 'Source Files'],
              ] as const
            ).map(([id, label]) => {
              const isActive = activeTab === id;
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => setActiveTab(id)}
                  className={`shrink-0 whitespace-nowrap border-b-2 py-1 transition-colors focus-visible:outline-2 focus-visible:outline-offset-4 focus-visible:outline-slate-900 ${
                    isActive
                      ? 'border-slate-900 text-slate-900'
                      : 'border-transparent text-slate-600 hover:text-slate-900'
                  }`}
                >
                  {label}
                </button>
              );
            })}
          </nav>

          <button
            type="button"
            onClick={handleCopyReport}
            className="inline-flex shrink-0 items-center gap-2 whitespace-nowrap rounded-lg bg-slate-900 px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-slate-800 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-slate-900"
          >
            {copied ? (
              <>
                <Check className="h-3.5 w-3.5" aria-hidden="true" />
                Copied Report
              </>
            ) : (
              <>
                <Copy className="h-3.5 w-3.5" aria-hidden="true" />
                Copy Report
              </>
            )}
          </button>
        </div>
      </header>

      <main className="mx-auto max-w-6xl px-6 py-10">
        {activeTab === 'overview' && (
          <div className="space-y-10">
            <section className="grid grid-cols-1 items-stretch gap-8 lg:grid-cols-12">
              <div className="flex flex-col justify-between lg:col-span-7">
                <div>
                  <p className="text-xs font-medium text-slate-500">
                    Stage 0 Environment Audit · Native Android Scaffold · Read-Only Preview
                  </p>
                  <h1 className="mt-3 text-3xl font-semibold tracking-tight text-slate-900 [text-wrap:balance] sm:text-4xl">
                    Original Android files are intact and unmodified.
                  </h1>
                  <p className="mt-4 max-w-2xl text-sm leading-relaxed text-slate-600 sm:text-base">
                    This preview runner exists solely so the Node.js development server starts on
                    port 3000. It does not replace the native Kotlin and Jetpack Compose project,
                    and no playback controls or placeholder music features are fabricated here.
                  </p>
                </div>

                <div className="mt-8 grid grid-cols-2 gap-6 border-t border-slate-200 pt-6 sm:grid-cols-4">
                  <div>
                    <p className="text-xs text-slate-500">Android Files</p>
                    <p className="mt-1 font-mono text-2xl font-medium tabular-nums text-slate-900">
                      {ORIGINAL_FILES.length}
                    </p>
                  </div>
                  <div>
                    <p className="text-xs text-slate-500">Blocked Checks</p>
                    <p className="mt-1 font-mono text-2xl font-medium tabular-nums text-red-700">
                      {counts.blocked}
                    </p>
                  </div>
                  <div>
                    <p className="text-xs text-slate-500">Missing Items</p>
                    <p className="mt-1 font-mono text-2xl font-medium tabular-nums text-amber-700">
                      {counts.missing}
                    </p>
                  </div>
                  <div>
                    <p className="text-xs text-slate-500">Target SDK</p>
                    <p className="mt-1 font-mono text-2xl font-medium tabular-nums text-slate-900">
                      36
                    </p>
                  </div>
                </div>
              </div>

              <div className="flex flex-col justify-between rounded-xl border border-slate-200 bg-white p-6 lg:col-span-5">
                <div className="flex items-center justify-between text-xs text-slate-500">
                  <span>MainActivity.kt</span>
                  <span className="font-mono">{AUDIT_META.applicationId}</span>
                </div>

                <div className="my-8 flex min-h-[220px] flex-col items-center justify-center rounded-lg border border-slate-200 bg-slate-50 px-6 text-center">
                  <p className="text-base font-medium text-slate-900">
                    {AUDIT_META.mainActivityText}
                  </p>
                  <p className="mt-2 text-xs text-slate-500">
                    MaterialTheme · Surface · Box(Alignment.Center)
                  </p>
                </div>

                <div className="flex items-center justify-between text-xs text-slate-500">
                  <span>Static representation of Compose entry point</span>
                  <button
                    type="button"
                    onClick={() => {
                      setSelectedFilePath('app/src/main/java/com/auralis/music/MainActivity.kt');
                      setActiveTab('files');
                    }}
                    className="shrink-0 whitespace-nowrap font-medium text-slate-900 underline underline-offset-4 hover:text-slate-700"
                  >
                    View Kotlin source
                  </button>
                </div>
              </div>
            </section>

            <section className="grid grid-cols-1 gap-8 border-t border-slate-200 pt-10 lg:grid-cols-2">
              <div>
                <h2 className="text-lg font-semibold text-slate-900">Exact Blockers</h2>
                <ol className="mt-4 divide-y divide-slate-200 border-y border-slate-200 bg-white">
                  {EXACT_BLOCKERS.map((blocker, index) => (
                    <li key={blocker} className="flex gap-4 px-5 py-3.5 text-sm text-slate-700">
                      <span className="font-mono text-xs text-slate-400 tabular-nums">
                        {String(index + 1).padStart(2, '0')}
                      </span>
                      <span>{blocker}</span>
                    </li>
                  ))}
                </ol>
              </div>

              <div>
                <h2 className="text-lg font-semibold text-slate-900">Recommended Next Task</h2>
                <ol className="mt-4 divide-y divide-slate-200 border-y border-slate-200 bg-white">
                  {NEXT_TASKS.map((task, index) => (
                    <li key={task} className="flex gap-4 px-5 py-3.5 text-sm text-slate-700">
                      <span className="font-mono text-xs text-slate-400 tabular-nums">
                        {String(index + 1).padStart(2, '0')}
                      </span>
                      <span>{task}</span>
                    </li>
                  ))}
                </ol>
                <div className="mt-4 text-xs text-slate-500">
                  Target branch:{' '}
                  <span className="font-mono text-slate-700">{AUDIT_META.targetBranch}</span>
                  {' · '}
                  Version:{' '}
                  <span className="font-mono text-slate-700">
                    {AUDIT_META.versionName} ({AUDIT_META.versionCode})
                  </span>
                </div>
              </div>
            </section>
          </div>
        )}

        {activeTab === 'audit' && (
          <section className="space-y-6">
            <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-end">
              <div>
                <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                  Environment Audit Checks
                </h1>
                <p className="mt-1 text-sm text-slate-600">
                  Observed container runtime: <span className="font-mono">{AUDIT_META.runtimeObserved}</span>
                </p>
              </div>

              <div
                role="tablist"
                aria-label="Filter audit checks by status"
                className="flex flex-wrap items-center gap-1 rounded-lg bg-slate-200/70 p-1"
              >
                {(['all', 'blocked', 'missing', 'unverified', 'present'] as const).map((status) => {
                  const active = auditFilter === status;
                  const count = status === 'all' ? counts.total : counts[status];
                  return (
                    <button
                      key={status}
                      role="tab"
                      aria-selected={active}
                      type="button"
                      onClick={() => setAuditFilter(status)}
                      className={`shrink-0 whitespace-nowrap rounded-md px-3 py-1.5 text-xs font-medium transition-colors ${
                        active
                          ? 'bg-white text-slate-900 shadow-xs'
                          : 'text-slate-600 hover:text-slate-900'
                      }`}
                    >
                      {status === 'all' ? 'All' : STATUS_LABEL[status]}{' '}
                      <span className="font-mono tabular-nums text-slate-400">{count}</span>
                    </button>
                  );
                })}
              </div>
            </div>

            <div className="overflow-x-auto rounded-xl border border-slate-200 bg-white">
              <table className="w-full min-w-[680px] border-collapse text-left text-sm">
                <thead>
                  <tr className="border-b border-slate-200 bg-slate-50 text-xs font-medium text-slate-500">
                    <th className="px-5 py-3">Area</th>
                    <th className="px-5 py-3">Status</th>
                    <th className="px-5 py-3">Finding</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-200">
                  {filteredChecks.map((check) => (
                    <tr key={check.id} className="align-top transition-colors hover:bg-slate-50">
                      <td className="px-5 py-4 font-medium text-slate-900 whitespace-nowrap">
                        {check.area}
                      </td>
                      <td className="px-5 py-4 whitespace-nowrap">
                        <span
                          className={`inline-flex items-center gap-1.5 text-xs font-medium ${STATUS_STYLE[check.status]}`}
                        >
                          <StatusIcon status={check.status} />
                          {STATUS_LABEL[check.status]}
                        </span>
                      </td>
                      <td className="px-5 py-4">
                        <p className="font-medium text-slate-900">{check.summary}</p>
                        <p className="mt-1 text-xs leading-relaxed text-slate-600">
                          {check.detail}
                        </p>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
        )}

        {activeTab === 'configuration' && (
          <section className="space-y-6">
            <div className="flex flex-col justify-between gap-4 lg:flex-row lg:items-end">
              <div>
                <h1 className="text-2xl font-semibold tracking-tight text-slate-900">
                  Gradle, SDK &amp; Kotlin Configuration
                </h1>
                <p className="mt-1 text-sm text-slate-600">
                  Parsed verbatim from the 9 native Android files in this workspace.
                </p>
              </div>

              <div className="flex flex-wrap items-center gap-3">
                <label className="relative flex items-center">
                  <Search
                    className="pointer-events-none absolute left-3 h-4 w-4 text-slate-400"
                    aria-hidden="true"
                  />
                  <input
                    type="search"
                    value={configQuery}
                    onChange={(e) => setConfigQuery(e.target.value)}
                    placeholder="Filter key, value, or file..."
                    className="h-9 w-60 rounded-lg border border-slate-200 bg-white pl-9 pr-3 text-sm text-slate-900 placeholder:text-slate-400 focus:border-slate-400 focus:outline-none"
                  />
                </label>

                <div className="flex flex-wrap items-center gap-1 rounded-lg bg-slate-200/70 p-1">
                  {(['All', 'Identity', 'SDK & JVM', 'Plugins', 'Dependencies', 'Gradle'] as const).map(
                    (cat) => (
                      <button
                        key={cat}
                        type="button"
                        onClick={() => setConfigCategory(cat)}
                        className={`shrink-0 whitespace-nowrap rounded-md px-2.5 py-1.5 text-xs font-medium transition-colors ${
                          configCategory === cat
                            ? 'bg-white text-slate-900 shadow-xs'
                            : 'text-slate-600 hover:text-slate-900'
                        }`}
                      >
                        {cat}
                      </button>
                    ),
                  )}
                </div>
              </div>
            </div>

            <div className="overflow-x-auto rounded-xl border border-slate-200 bg-white">
              <table className="w-full min-w-[680px] border-collapse text-left text-sm">
                <thead>
                  <tr className="border-b border-slate-200 bg-slate-50 text-xs font-medium text-slate-500">
                    <th className="px-5 py-3">Category</th>
                    <th className="px-5 py-3">Key</th>
                    <th className="px-5 py-3">Declared Value</th>
                    <th className="px-5 py-3">Source File</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-200">
                  {filteredConfig.length === 0 ? (
                    <tr>
                      <td colSpan={4} className="px-5 py-8 text-center text-sm text-slate-500">
                        No configuration entries match your filter.
                      </td>
                    </tr>
                  ) : (
                    filteredConfig.map((entry) => (
                      <tr
                        key={`${entry.category}-${entry.key}`}
                        className="transition-colors hover:bg-slate-50"
                      >
                        <td className="px-5 py-3 text-xs text-slate-500 whitespace-nowrap">
                          {entry.category}
                        </td>
                        <td className="px-5 py-3 font-mono text-xs text-slate-900 whitespace-nowrap">
                          {entry.key}
                        </td>
                        <td className="px-5 py-3 font-mono text-xs tabular-nums text-slate-700">
                          {entry.value}
                        </td>
                        <td className="px-5 py-3 text-xs text-slate-500 whitespace-nowrap">
                          <button
                            type="button"
                            onClick={() => {
                              setSelectedFilePath(entry.source);
                              setActiveTab('files');
                            }}
                            className="font-mono hover:text-slate-900 hover:underline underline-offset-4"
                          >
                            {entry.source}
                          </button>
                        </td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </section>
        )}

        {activeTab === 'files' && (
          <section className="grid grid-cols-1 gap-6 lg:grid-cols-12">
            <aside className="lg:col-span-4">
              <h1 className="text-lg font-semibold text-slate-900">Original Android Files</h1>
              <p className="mt-1 text-xs text-slate-500">
                Read-only snapshot · {ORIGINAL_FILES.length} files untouched
              </p>

              <ul className="mt-4 divide-y divide-slate-200 overflow-hidden rounded-xl border border-slate-200 bg-white">
                {ORIGINAL_FILES.map((file) => {
                  const active = file.path === selectedFile.path;
                  return (
                    <li key={file.path}>
                      <button
                        type="button"
                        onClick={() => setSelectedFilePath(file.path)}
                        className={`flex w-full items-start gap-3 px-4 py-3 text-left transition-colors ${
                          active ? 'bg-slate-100 text-slate-900' : 'text-slate-700 hover:bg-slate-50'
                        }`}
                      >
                        <FileCode2
                          className="mt-0.5 h-4 w-4 shrink-0 text-slate-400"
                          aria-hidden="true"
                        />
                        <div className="min-w-0 flex-1">
                          <p className="truncate font-mono text-xs font-medium">{file.path}</p>
                          <p className="mt-0.5 text-xs text-slate-500 tabular-nums">
                            {file.kind} · {file.lines} lines · {file.bytes} B
                          </p>
                        </div>
                      </button>
                    </li>
                  );
                })}
              </ul>
            </aside>

            <div className="overflow-hidden rounded-xl border border-slate-200 bg-white lg:col-span-8">
              <div className="flex items-center justify-between gap-4 border-b border-slate-200 bg-slate-50 px-5 py-3">
                <p className="truncate font-mono text-xs font-medium text-slate-900">
                  {selectedFile.path}
                </p>
                <span className="shrink-0 whitespace-nowrap text-xs text-slate-500 tabular-nums">
                  {selectedFile.kind} · {selectedFile.lines} lines
                </span>
              </div>
              <pre className="max-h-[600px] overflow-auto p-5 text-xs leading-6 text-slate-800">
                <code>{selectedFile.content}</code>
              </pre>
            </div>
          </section>
        )}
      </main>

      <footer className="mt-12 border-t border-slate-200 bg-white">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-6 py-4 text-xs text-slate-500">
          <span>AURALIS · Native Android Project Scaffold (com.auralis.music)</span>
          <span>
            Web runner added only to satisfy port 3000 dev server · Original Android files untouched
          </span>
        </div>
      </footer>
    </div>
  );
}
