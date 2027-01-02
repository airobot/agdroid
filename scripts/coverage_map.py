#!/usr/bin/env python3
"""Карта покрытия agdroid: экраны со снимками, файлы и тесты всех уровней в одном HTML.

Читает отчёт JaCoCo и результаты JVM-тестов из app/build (их готовит scripts/coverage-map.sh), список e2e из
app/src/androidTest и пишет app/build/coverage-map/index.html. Снимки встраиваются в файл, его можно переслать.
"""
import base64
import html
import re
import subprocess
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
APP = ROOT / "app"
OUT = APP / "build" / "coverage-map"
JACOCO = APP / "build/reports/coverage/test/debug/report.xml"
RESULTS = APP / "build/test-results/testDebugUnitTest"
E2E = APP / "src/androidTest/java/dev/agdroid/e2e"
DEVICE = APP / "src/androidTest/java/dev/agdroid/device"

# Экран: снимки, файлы (путь от dev/agdroid), функции MainActivity, тесты («Класс» или «Класс.метод»).
SCREENS = [
    dict(id="hosts", name="Хосты", what="Список сопряжённых маков, переход в настройки",
         shots=["docs/screenshots/fold/0-hosts-before.png"], files=["hosts/HostStore.kt"],
         main=["HostsScreen", "HostRow", "NotificationsRow", "onCreate", "onResume", "onNewIntent", "<init>", "enableNotifications"],
         tests=["AppLockTest", "HostsJourneyTest"], e2e=["SessionsE2ETest"]),
    dict(id="add", name="Добавление хоста", what="Скан QR-кода или код текстом, сопряжение по ssh",
         shots=[], files=["ui/QrScanner.kt", "hosts/Pairer.kt", "core/PairingCode.kt", "core/QrDecode.kt"],
         main=["AddHostScreen", "AddHostContent"],
         tests=["PairingCodeTest", "QrDecodeTest", "HostsJourneyTest.aFirstLaunchLeadsToAddingAHostAndBack"] + [f"HostIntegrationTest.{t}" for t in (
             "pairingRegistersPhoneKeyAndPinsHost", "hostPairedWithTheOldKeyPairsAgainInItsPlace", "secondHostPairsWithTheKeyTheFirstUses",
             "pairingStopsWhenHostKeyNotInCode", "declinedPairingIsReported", "pinnedKeyMismatchStops", "unknownKeyIsOfferedOnce")],
         e2e=[]),
    dict(id="sessions", name="Сессии хоста", what="Дерево сессий, статусы, поиск, фильтр, меню строки",
         shots=["docs/readme/sessions.png"],
         files=["ui/SessionsScreen.kt", "ui/SessionActionsUi.kt", "ui/StatusMark.kt", "ui/Grouped.kt", "ui/InfoLine.kt", "ui/PanelDock.kt", "core/SessionList.kt",
                "core/Snooze.kt", "core/SessionActions.kt", "core/SessionInfo.kt", "core/Panels.kt", "core/CatalogModel.kt", "core/CatalogCursor.kt", "ssh/CatalogStream.kt", "ssh/CatalogHub.kt", "core/Backoff.kt"],
         main=["HostDetailScreen"],
         tests=["SessionsScreenTest", "HostActionsTest", "HostsJourneyTest", "NewSessionSheetTest", "CloseDialogTest", "SessionActionsTest", "SessionInfoTest", "CatalogTest", "CatalogHubTest"] + [f"HostIntegrationTest.{t}" for t in (
             "streamShowsSessionsAndAnswersPings", "blockedSessionMovesToTop", "changedHostKeyStopsTheStreamWithThePresentedKey",
             "reconnectsAfterChannelClosed", "silenceReopensStream", "oldAgtermIsRefused", "aNonLatinNameReachesTheMacIntact")],
         e2e=["SessionsE2ETest"]),
    dict(id="terminal", name="Терминал", what="Панель сессии: ввод, ряды клавиш, половины, HUD, размер хоста",
         shots=["docs/readme/terminal.png"],
         files=["ui/TerminalScreen.kt", "ui/ReplayHold.kt", "ui/PaneSwitcher.kt", "ui/HudPanel.kt", "ui/ImageViewer.kt", "core/Hud.kt", "core/TerminalFontSize.kt",
                "ui/ImagePaste.kt", "core/PastedImage.kt", "core/ComposeSend.kt", "core/ComposeDrafts.kt", "core/ImagePath.kt", "core/ZmxLead.kt", "core/PaneSides.kt", "core/TextSymbols.kt", "core/Presentation.kt",
                "ssh/PaneController.kt", "ssh/PresentStream.kt"],
         main=["PaneScreen", "PaneTerminal", "CustomCommandsMenu"],
         tests=["TerminalChromeTest", "ReplayHoldTest", "TerminalLinkTest", "HudPanelTest", "HudMarkdownTest", "PaneSwipeTest", "PaneSwitcherTest", "ComposingDiffTest", "PaneIntegrationTest", "PresentStreamTest",
                "PresentationTest", "ZmxLeadTest", "ComposeSendTest", "ComposeDraftsTest", "ImagePathTest", "TerminalFontSizeTest", "ContrastFloorTest", "KittyPlaceholderTest", "TerminalLinksTest"],
         e2e=["TerminalE2ETest"]),
    dict(id="question", name="Вопрос агента", what="Карточка agtermctl ask поверх списка",
         shots=["docs/readme/question.png"], files=["ui/QuestionCard.kt", "ui/QuestionExcerpt.kt", "core/Ask.kt", "ssh/Questions.kt"],
         main=[], tests=["QuestionCardTest", "AskTest", "HostIntegrationTest.questionAnswerReachesMac"], e2e=["PanePagesE2ETest"]),
    dict(id="panepages", name="Страница поверх панели", what="Страницы и вопросы, которые программа открыла в панели",
         shots=["docs/screenshots/pane-pages/0-markdown.png", "docs/screenshots/pane-pages/7-ask-choices.png"],
         files=["ui/PaneOverlay.kt", "core/FormDraft.kt"], main=[], tests=["PaneOverlayTest", "FormDraftTest"], e2e=["PanePagesE2ETest"]),
    dict(id="pages", name="Страницы", what="HTML, markdown, diff, текст и лог, проброс dev-сервера",
         shots=["docs/readme/md.png", "docs/readme/diff.png"],
         files=["ui/PageScreen.kt", "ui/FilesPage.kt", "core/Folder.kt", "core/FolderModel.kt", "core/ReviewVersions.kt", "core/FileTree.kt", "ui/PdfPages.kt", "ui/TextPage.kt", "ui/PageProfiles.kt", "ui/ReviewScreen.kt", "core/Pages.kt", "core/MarkdownPage.kt", "core/DiffPage.kt", "core/Review.kt", "core/ReviewContent.kt", "core/ReviewDiff.kt", "core/ReviewHtml.kt", "core/OfflinePage.kt", "core/ReviewModel.kt", "core/ReviewPage.kt", "ssh/ReviewReplica.kt",
                "core/TextPage.kt", "core/ForwardedPage.kt", "core/PageBridge.kt", "core/DelimitedText.kt", "core/ScrollBars.kt", "ssh/PageServe.kt", "ssh/PageLink.kt", "ssh/PhoneForward.kt"],
         main=[], tests=["PageScreenTest", "FolderTest", "FolderModelTest", "FolderReviewTest", "PdfZoomTest", "TextPageWebTest", "TextToolsTest", "PagesTest", "MarkdownPageTest", "DiffPageTest", "ReviewTest", "ReviewModelTest", "ReviewDiffTest", "ReviewHtmlTest", "OfflinePagesWebTest", "ReviewReplicaTest", "TextPageTest", "ForwardedPageTest", "PageBridgeTest", "DelimitedTextTest", "ScrollBarsTest",
                          "PageIntegrationTest", "PhoneForwardTest"], e2e=["PagesE2ETest", "PageProfilesTest", "PageBridgeWebTest"]),
    dict(id="settings", name="Настройки", what="Уведомления, тема, язык, безопасность, экран, терминал",
         shots=["docs/readme/settings-light.png"], files=["ui/SettingsScreen.kt", "ui/Theme.kt"], main=[],
         tests=["SettingsScreenTest", "LocalizationTest"], e2e=[]),
    dict(id="about", name="О приложении и обновления", what="Версия, лицензии, история изменений, проверка и установка обновлений",
         shots=["docs/screenshots/tablet/15-about.png", "build/coverage-map/shots/changelog.png"],
         files=["ui/About.kt", "ui/UpdateCheck.kt", "ui/UpdateInstall.kt", "core/Updates.kt"], main=[], tests=["AboutTest", "UpdatesTest", "UpdateCheckTest", "UpdateInstallTest"], e2e=[]),
    dict(id="welcome", name="Первый запуск", what="Предложение включить уведомления и вход по отпечатку",
         shots=["build/coverage-map/shots/welcome.png"], files=["ui/Welcome.kt"], main=[], tests=["WelcomeTest", "HostsJourneyTest.aFirstLaunchLeadsToAddingAHostAndBack"], e2e=[]),
    dict(id="lock", name="Замок и подтверждение", what="Вход по отпечатку, окно отпечатка или PIN перед подключением",
         shots=["build/coverage-map/shots/lock.png"], files=["ui/AppLock.kt", "core/LockRule.kt", "ssh/PresenceGate.kt", "ssh/DeviceKey.kt", "ssh/HostLogin.kt"],
         main=["unlock", "askPresence"], tests=["LockRuleTest", "PresenceGateTest", "AppLockTest"], e2e=["DeviceKeyTest"]),
    dict(id="notify", name="Уведомления в фоне", what="Служба наблюдения: агент ждёт, вопрос, мак свободен",
         shots=[], files=["service/WatchService.kt", "service/NetworkReturn.kt", "service/BootReceiver.kt", "core/AlertRules.kt", "core/MacFeed.kt", "ssh/HostWatch.kt"],
         main=[], tests=["AlertRulesTest", "BootReceiverTest", "WatchNotificationsTest", "WatchSyncTest", "HostIntegrationTest.watchAlertsOnlyWhenMacIsFree"], e2e=["NotificationE2ETest"]),
]

LEVELS = [
    ("unit", "Юнит", "Чистая логика: core/, разбор кадров, правила"),
    ("integ", "Интеграция", "Против подставного мака по ssh (FakeMac, Apache MINA)"),
    ("ui", "UI (Robolectric)", "Экраны Compose и виджет терминала в JVM"),
    ("e2e", "На устройстве", "E2E против мака с agterm (scripts/e2e.sh) и Keystore с WebView без мака (am instrument), вручную"),
]


def level_of(pkg: str, cls: str) -> str:
    if pkg == "ui" or pkg == "service":
        return "ui"
    if pkg == "ssh" and cls != "PresenceGateTest":
        return "integ"
    return "unit"


def counter(e, kind="LINE"):
    for c in e.findall("counter"):
        if c.get("type") == kind:
            return int(c.get("covered")), int(c.get("missed"))
    return 0, 0


def pct(cov, miss):
    return None if cov + miss == 0 else 100.0 * cov / (cov + miss)


def heat(p):
    """Цвет от красного через жёлтый к зелёному; серый — нечего считать."""
    if p is None:
        return "#8a8f98"
    h = 0 + 130 * (p / 100) ** 1.2
    return f"hsl({h:.0f} 62% 45%)"


def short_method(name):
    base = re.split(r"\$", name)[0]
    return {"<init>": "конструктор", "<clinit>": "инициализация"}.get(base, base)


def load_coverage():
    root = ET.parse(JACOCO).getroot()
    files, methods = {}, defaultdict(lambda: defaultdict(lambda: [0, 0, 10**9]))
    for pkg in root.findall("package"):
        p = pkg.get("name").removeprefix("dev/agdroid/")
        for sf in pkg.findall("sourcefile"):
            cov, miss = counter(sf)
            if cov + miss:
                files[f"{p}/{sf.get('name')}"] = (cov, miss)
        for cl in pkg.findall("class"):
            key = f"{p}/{cl.get('sourcefilename')}"
            for m in cl.findall("method"):
                cov, miss = counter(m)
                agg = methods[key][short_method(m.get("name"))]
                agg[0] += cov; agg[1] += miss; agg[2] = min(agg[2], int(m.get("line") or 0))
    return counter(root), files, methods


def load_results():
    tests = {}
    for f in sorted(RESULTS.glob("TEST-*.xml")):
        suite = ET.parse(f).getroot()
        for tc in suite.findall("testcase"):
            full = tc.get("classname").removeprefix("dev.agdroid.")
            pkg, cls = full.rsplit(".", 1)
            state = "fail" if tc.find("failure") is not None or tc.find("error") is not None else (
                "skip" if tc.find("skipped") is not None else "pass")
            tests[f"{cls}.{tc.get('name')}"] = dict(pkg=pkg, cls=cls, name=tc.get("name"), time=float(tc.get("time")), state=state,
                                                   level=level_of(pkg, cls))
    return tests


def load_e2e():
    out = {}
    for f in sorted([*E2E.glob("*.kt"), *DEVICE.glob("*.kt")]):
        for name in re.findall(r"@Test\s+fun\s+(\w+)", f.read_text()):
            out[f"{f.stem}.{name}"] = dict(cls=f.stem, name=name)
    return out


def thumb(rel):
    src = (APP / rel) if rel.startswith("build/") else (ROOT / rel)
    if not src.exists():
        return None
    dst = OUT / "thumbs" / (rel.replace("/", "_"))
    dst.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["sips", "-Z", "720", str(src), "--out", str(dst)], check=True, capture_output=True)
    return "data:image/png;base64," + base64.b64encode(dst.read_bytes()).decode()


def words(name):
    """aLongSwipeLeft… → a long swipe left…"""
    return re.sub(r"(?<=[a-z0-9])(?=[A-Z])", " ", name).lower()


def main():
    total, files, methods = load_coverage()
    tests = load_results()
    e2e = load_e2e()
    claimed = set()

    def screen_tests(s):
        picked = []
        for t in s["tests"]:
            if "." in t:
                if t in tests:
                    picked.append(t)
            else:
                picked += [k for k, v in tests.items() if v["cls"] == t]
        return picked

    cards, matrix_rows = [], []
    for s in SCREENS:
        cov = miss = 0
        parts, gaps = [], []
        for f in s["files"]:
            claimed.add(f)
            c, m = files.get(f, (0, 0))
            cov += c; miss += m
            parts.append((f, c, m))
            for name, (mc, mm, line) in methods.get(f, {}).items():
                if mm >= 3:
                    gaps.append((f, name, mc, mm, line))
        if s["main"]:
            mc_sum = mm_sum = 0
            for name, (mc, mm, line) in methods.get("ui/MainActivity.kt", {}).items():
                if name in s["main"]:
                    mc_sum += mc; mm_sum += mm
                    if mm >= 3:
                        gaps.append(("ui/MainActivity.kt", name, mc, mm, line))
            cov += mc_sum; miss += mm_sum
            parts.append(("ui/MainActivity.kt · " + ", ".join(s["main"]), mc_sum, mm_sum))
        p = pct(cov, miss)
        st = screen_tests(s)
        claimed.update(st)
        by_level = defaultdict(list)
        for t in st:
            by_level[tests[t]["level"]].append(t)
        e2e_names = [k for k in e2e if e2e[k]["cls"] in s["e2e"]]
        by_level["e2e"] = e2e_names
        s.update(p=p, cov=cov, miss=miss, parts=parts, by_level=by_level,
                 gaps=sorted(gaps, key=lambda g: -g[3])[:8], imgs=[i for i in (thumb(x) for x in s["shots"]) if i])
        matrix_rows.append(s)

    # что тестами есть, но к экрану не привязано
    loose = defaultdict(list)
    for k, v in tests.items():
        if k not in claimed and v["cls"] not in ("ReadmeShots", "CoverageMapShots"):
            loose[v["level"]].append(k)

    passed = sum(1 for v in tests.values() if v["state"] == "pass")
    failed = sum(1 for v in tests.values() if v["state"] == "fail")
    level_counts = {lv: sum(1 for v in tests.values() if v["level"] == lv and v["cls"] not in ("ReadmeShots", "CoverageMapShots"))
                    for lv, _, _ in LEVELS}
    level_counts["e2e"] = len(e2e)
    level_time = {lv: sum(v["time"] for v in tests.values() if v["level"] == lv) for lv, _, _ in LEVELS}

    layers = defaultdict(lambda: [0, 0])
    for f, (c, m) in files.items():
        layers[f.split("/")[0]][0] += c; layers[f.split("/")[0]][1] += m

    e = html.escape
    tp = pct(*total)
    out = []
    w = out.append
    w(f"""<!DOCTYPE html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>agdroid — карта покрытия</title><style>
:root{{--bg:#f6f7f9;--card:#fff;--fg:#1c1f24;--mute:#5f6670;--line:#e3e6ea}}
@media (prefers-color-scheme:dark){{:root{{--bg:#16181c;--card:#1f2228;--fg:#e8eaed;--mute:#9aa0a8;--line:#30343b}}}}
*{{box-sizing:border-box}}body{{margin:0;font:15px/1.45 system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:var(--bg);color:var(--fg)}}
header{{padding:28px 32px 8px}}h1{{margin:0 0 4px;font-size:26px}}.sub{{color:var(--mute)}}
nav{{position:sticky;top:0;z-index:5;background:var(--bg);padding:10px 32px;border-bottom:1px solid var(--line);display:flex;gap:8px;flex-wrap:wrap}}
nav a{{padding:6px 14px;border-radius:999px;text-decoration:none;color:var(--fg);border:1px solid var(--line)}}nav a:hover{{background:var(--card)}}
section{{padding:20px 32px}}h2{{font-size:20px;margin:8px 0 14px}}
.kpis{{display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:12px}}
.kpi{{background:var(--card);border:1px solid var(--line);border-radius:14px;padding:14px 16px}}.kpi b{{display:block;font-size:26px}}.kpi span{{color:var(--mute);font-size:13px}}
.bar{{height:8px;border-radius:4px;background:var(--line);overflow:hidden;margin-top:8px}}.bar i{{display:block;height:100%}}
.legend{{display:flex;align-items:center;gap:10px;color:var(--mute);font-size:13px;margin:6px 0 16px}}
.legend .grad{{width:220px;height:10px;border-radius:5px;background:linear-gradient(90deg,{heat(0)},{heat(50)},{heat(80)},{heat(100)})}}
.screens{{display:grid;grid-template-columns:repeat(auto-fill,minmax(300px,1fr));gap:18px}}
.scr{{background:var(--card);border:1px solid var(--line);border-radius:16px;overflow:hidden;display:flex;flex-direction:column}}
.shots{{position:relative;display:flex;gap:6px;padding:10px;height:300px;align-items:flex-start;justify-content:center;overflow:hidden}}
.shots img{{max-height:280px;max-width:100%;border-radius:10px;object-fit:contain;flex:0 1 auto;min-width:0}}
.shots .tint{{position:absolute;inset:0;mix-blend-mode:multiply;opacity:.38;pointer-events:none}}
.shots .none{{margin:auto;color:var(--mute);text-align:center;font-size:13px}}
.badge{{position:absolute;right:12px;bottom:12px;color:#fff;font-weight:700;font-size:20px;padding:4px 12px;border-radius:999px;box-shadow:0 2px 8px #0005}}
.body{{padding:12px 16px 16px}}.body h3{{margin:0;font-size:17px}}.body .what{{color:var(--mute);font-size:13px;margin:2px 0 10px}}
.lv{{display:flex;gap:6px;flex-wrap:wrap;margin:8px 0}}.chip{{font-size:12px;padding:2px 9px;border-radius:999px;border:1px solid var(--line)}}
.chip.zero{{opacity:.55;text-decoration:line-through}}
details{{margin-top:6px}}summary{{cursor:pointer;color:var(--mute);font-size:13px}}
table{{border-collapse:collapse;width:100%;font-size:13px}}td,th{{padding:4px 6px;border-bottom:1px solid var(--line);text-align:left;vertical-align:top}}
th{{color:var(--mute);font-weight:600}}td.num{{text-align:right;white-space:nowrap}}.dot{{display:inline-block;width:10px;height:10px;border-radius:3px;margin-right:6px;vertical-align:-1px}}
.tree{{display:flex;flex-wrap:wrap;gap:3px}}.cell{{color:#fff;border-radius:6px;padding:6px 8px;font-size:12px;min-height:58px;overflow:hidden;cursor:default}}
.cell b{{display:block;font-size:13px}}.layer{{margin-bottom:18px}}.layer h3{{margin:0 0 6px;font-size:15px}}
.matrix td,.matrix th{{text-align:center;padding:8px}}.matrix td:first-child,.matrix th:first-child{{text-align:left}}
.mcell{{border-radius:8px;padding:6px 0;color:#fff;font-weight:600}}.mcell.zero{{background:var(--line);color:var(--mute);font-weight:400}}
.note{{background:var(--card);border:1px solid var(--line);border-radius:12px;padding:12px 16px;color:var(--mute);font-size:13px;margin-top:14px}}
.pass{{color:hsl(130 55% 40%)}}.fail{{color:hsl(0 65% 50%)}}.skip{{color:var(--mute)}}
code{{font:12px ui-monospace,Menlo,monospace}}a{{color:inherit}}.matrix a{{text-decoration:none;border-bottom:1px dotted var(--mute)}}
</style></head><body>
<header><h1>agdroid — карта покрытия</h1>
<div class="sub">Сборка от {datetime.now():%d.%m.%Y %H:%M} · JVM-тесты с JaCoCo · снимки экранов из docs/ и Robolectric</div></header>
<nav><a href="#summary">Сводка</a><a href="#screens">Экраны</a><a href="#matrix">Экраны × уровни тестов</a><a href="#files">Файлы</a><a href="#tests">Все тесты</a></nav>
<section id="summary"><h2>Сводка</h2><div class="kpis">
<div class="kpi"><span>Строки кода под тестами</span><b>{tp:.0f}%</b><span>{total[0]} из {total[0]+total[1]}</span><div class="bar"><i style="width:{tp:.0f}%;background:{heat(tp)}"></i></div></div>""")
    for name, label in (("core", "core/ логика"), ("ssh", "ssh/ связь с маком"), ("hosts", "hosts/ сопряжение"), ("ui", "ui/ экраны"), ("service", "service/ фон")):
        c, m = layers[name]; lp = pct(c, m)
        w(f'<div class="kpi"><span>{e(label)}</span><b>{lp:.0f}%</b><span>{c} из {c+m}</span><div class="bar"><i style="width:{lp:.0f}%;background:{heat(lp)}"></i></div></div>')
    w(f'</div><div class="kpis" style="margin-top:12px">')
    for lv, label, desc in LEVELS:
        t = f"{level_time[lv]:.0f} с" if lv != "e2e" else "не в CI"
        w(f'<div class="kpi"><span>{e(label)}</span><b>{level_counts[lv]}</b><span>{e(desc)} · {t}</span></div>')
    w(f'</div><div class="note">Прогон JVM-тестов: <span class="pass">{passed} прошли</span>'
      + (f', <span class="fail">{failed} упали</span>' if failed else "")
      + '. Покрытие считает только JVM-тесты (юнит, интеграция, Robolectric). Тесты на устройстве (E2E против мака, Keystore и WebView) в покрытие не входят: '
        'на карте они показаны отдельным уровнем. Модуль <code>terminal/</code> (Termux) JaCoCo не меряет, его тесты учтены в счётчиках.</div></section>')

    w('<section id="screens"><h2>Экраны</h2><div class="legend">0%<span class="grad"></span>100% · оттенок снимка и значок — доля строк экрана под тестами</div><div class="screens">')
    for s in SCREENS:
        p = s["p"]; col = heat(p)
        imgs = "".join(f'<img src="{i}" alt="">' for i in s["imgs"]) or '<div class="none">Снимка нет:<br>экран не показать без мака или камеры</div>'
        chips = ""
        for lv, label, _ in LEVELS:
            n = len(s["by_level"][lv])
            chips += f'<span class="chip{" zero" if n == 0 else ""}">{e(label)}: {n}</span>'
        rows = "".join(
            f'<tr><td><span class="dot" style="background:{heat(pct(c, m))}"></span><code>{e(f)}</code></td><td class="num">'
            f'{"—" if pct(c, m) is None else f"{pct(c, m):.0f}%"}</td><td class="num">{c}/{c+m}</td></tr>' for f, c, m in s["parts"])
        gaps = "".join(f'<tr><td><code>{e(f.split("/")[-1])}:{line}</code> {e(n)}</td><td class="num">{mm} строк</td></tr>'
                       for f, n, mc, mm, line in s["gaps"]) or '<tr><td>Крупных непокрытых функций нет</td></tr>'
        tl = ""
        for lv, label, _ in LEVELS:
            for t in s["by_level"][lv]:
                if lv == "e2e":
                    tl += f'<tr><td>{e(label)}</td><td><code>{e(t)}</code></td><td class="skip">вручную</td></tr>'
                else:
                    v = tests[t]
                    tl += f'<tr><td>{e(label)}</td><td><code>{e(v["cls"])}</code> {e(words(v["name"]))}</td><td class="{v["state"]}">{v["state"]}</td></tr>'
        w(f'''<div class="scr" id="s-{s["id"]}"><div class="shots">{imgs}<div class="tint" style="background:{col}"></div>
<div class="badge" style="background:{col}">{"—" if p is None else f"{p:.0f}%"}</div></div>
<div class="body"><h3>{e(s["name"])}</h3><div class="what">{e(s["what"])} · {s["cov"]} из {s["cov"]+s["miss"]} строк</div>
<div class="lv">{chips}</div>
<details><summary>Файлы экрана</summary><table>{rows}</table></details>
<details><summary>Что не покрыто (крупнее всего)</summary><table>{gaps}</table></details>
<details><summary>Тесты экрана ({sum(len(v) for v in s["by_level"].values())})</summary><table>{tl}</table></details>
</div></div>''')
    w('</div></section>')

    w('<section id="matrix"><h2>Экраны × уровни тестов</h2><table class="matrix"><tr><th>Экран</th><th>Покрытие строк</th>')
    w("".join(f"<th>{e(label)}</th>" for _, label, _ in LEVELS) + "</tr>")
    for s in SCREENS:
        p = s["p"]
        w(f'<tr><td><a href="#s-{s["id"]}">{e(s["name"])}</a></td><td><div class="mcell" style="background:{heat(p)}">{p:.0f}%</div></td>')
        for lv, _, _ in LEVELS:
            n = len(s["by_level"][lv])
            # насыщенность по числу тестов: 0 — серое, 10 и больше — полностью зелёное
            w(f'<td><div class="mcell{" zero" if n == 0 else ""}" style="{"" if n == 0 else "background:" + heat(min(100, 30 + n * 7))}">{n}</div></td>')
        w("</tr>")
    w('</table><div class="note">Число в клетке — тесты уровня, которые проверяют экран. Серое — уровнем не проверяется.</div>')
    if any(loose.values()):
        w('<div class="note">Не привязаны к экрану: ' + "; ".join(
            f"{label}: " + ", ".join(sorted({tests[t]['cls'] for t in loose[lv]})) for lv, label, _ in LEVELS if loose[lv]) + "</div>")
    w("</section>")

    w('<section id="files"><h2>Файлы</h2><div class="legend">Размер клетки — строки кода, цвет — доля под тестами</div>')
    for layer in ("ui", "ssh", "core", "hosts", "service"):
        items = sorted(((f, c, m) for f, (c, m) in files.items() if f.startswith(layer + "/")), key=lambda x: -(x[1] + x[2]))
        c, m = layers[layer]
        w(f'<div class="layer"><h3>{layer}/ · {pct(c, m):.0f}%</h3><div class="tree">')
        for f, c, m in items:
            n = c + m; p = pct(c, m)
            w(f'<div class="cell" style="background:{heat(p)};flex:{n} 1 {max(70, min(n * 1.4, 520)):.0f}px" '
              f'title="{e(f)}: {c} из {n} строк">'
              f'<b>{e(f.split("/")[-1])}</b>{p:.0f}% · {n}</div>')
        w("</div></div>")
    w("</section>")

    w('<section id="tests"><h2>Все тесты</h2><table><tr><th>Уровень</th><th>Класс</th><th>Тестов</th><th>Время</th><th>Итог</th></tr>')
    by_cls = defaultdict(list)
    for k, v in tests.items():
        if v["cls"] not in ("ReadmeShots", "CoverageMapShots"):
            by_cls[(v["level"], v["pkg"], v["cls"])].append(v)
    order = {lv: i for i, (lv, _, _) in enumerate(LEVELS)}
    labels = {lv: label for lv, label, _ in LEVELS}
    for (lv, pkg, cls), vs in sorted(by_cls.items(), key=lambda x: (order[x[0][0]], x[0][1], x[0][2])):
        bad = sum(1 for v in vs if v["state"] == "fail")
        names = "".join(f"<li>{e(words(v['name']))}</li>" for v in vs)
        w(f'<tr><td>{e(labels[lv])}</td><td><details><summary><code>{e(pkg)}/{e(cls)}</code></summary><ul>{names}</ul></details></td>'
          f'<td class="num">{len(vs)}</td><td class="num">{sum(v["time"] for v in vs):.1f} с</td>'
          f'<td class="{"fail" if bad else "pass"}">{"упало " + str(bad) if bad else "прошли"}</td></tr>')
    for cls in sorted({v["cls"] for v in e2e.values()}):
        names = "".join(f"<li>{e(words(v['name']))}</li>" for v in e2e.values() if v["cls"] == cls)
        w(f'<tr><td>На устройстве</td><td><details><summary><code>{"device" if (DEVICE / f"{cls}.kt").exists() else "e2e"}/{e(cls)}</code></summary><ul>{names}</ul></details></td>'
          f'<td class="num">{names.count("<li>")}</td><td class="num">—</td><td class="skip">scripts/e2e.sh, вручную</td></tr>')
    w("</table></section></body></html>")

    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "index.html").write_text("".join(out))
    print(OUT / "index.html")


if __name__ == "__main__":
    sys.exit(main())
