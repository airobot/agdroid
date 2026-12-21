#!/usr/bin/env python3
"""Путь пользователя с первой установки: снимки JourneyShots и docs/ по шагам в app/build/journey/index.html."""
import base64, html, subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
J = ROOT / "app/build/journey"
STEPS = [
    ("Первый запуск", [
        ("app/build/journey/01-welcome.png", "Приветствие: уведомления и вход по отпечатку, оба выключены"),
        ("app/build/journey/02-hosts-empty.png", "Хостов ещё нет: подсказка, где на маке взять код"),
        ("app/build/journey/03-add-host.png", "Добавить хост: имя телефона, скан QR или код текстом. Камеру спрашивает только по «Сканировать QR»"),
    ]),
    ("Хост сопряжён", [
        ("app/build/journey/04-hosts-one.png", "Хост в списке; на снимке «недоступен», потому что настоящего мака нет"),
        ("app/build/journey/10-sessions-connecting.png", "Открыли хост: подключение"),
    ]),
    ("Сессии хоста", [
        ("app/build/journey/11-sessions-all-kinds.png", "Все виды строк: «Ждут вас», вопрос, ждёт, идёт, готово, флажок, разделённая, компаньон, страница, без статуса, завершена, усыплённые"),
        ("app/build/journey/12-sessions-empty.png", "На маке нет сессий"),
        ("app/build/journey/13-sessions-connection-lost.png", "Связь пропала: последний список и повтор сам"),
        ("app/build/journey/14-sessions-key-changed.png", "Мак показал другой ключ: сессии не отдаются"),
        ("app/build/journey/15-question.png", "Вопрос агента поверх списка"),
    ]),
    ("Внутри сессии", [
        ("docs/readme/terminal.png", "Терминал с рядами клавиш"),
        ("docs/screenshots/tablet/11-split-left.png", "Разделённая сессия: «Левая | Правая», теперь и свайпом вбок"),
        ("docs/screenshots/pane-pages/0-markdown.png", "Страница, открытая программой в панели"),
        ("docs/screenshots/pane-pages/7-ask-choices.png", "Вопрос, открытый в панели"),
        ("app/build/journey/30-image-viewer.png", "Картинка из терминала на весь экран: превью резко, вдвое крупнее, щипок увеличивает"),
    ]),
    ("Страницы-строки", [
        ("docs/readme/md.png", "Markdown"),
        ("docs/readme/diff.png", "Diff"),
    ]),
    ("Настройки и безопасность", [
        ("app/build/journey/05-settings.png", "Настройки"),
        ("app/build/coverage-map/shots/lock.png", "Замок при открытии"),
        ("app/build/coverage-map/shots/changelog.png", "История изменений"),
    ]),
]

def img(rel):
    src = ROOT / rel
    if not src.exists():
        return None
    dst = J / "thumbs" / rel.replace("/", "_")
    dst.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["sips", "-Z", "900", str(src), "--out", str(dst)], check=True, capture_output=True)
    return "data:image/png;base64," + base64.b64encode(dst.read_bytes()).decode()

e = html.escape
out = ["""<!DOCTYPE html><html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>agdroid — путь пользователя</title><style>
body{margin:0;font:15px/1.45 system-ui,-apple-system,Roboto,sans-serif;background:#16181c;color:#e8eaed}
header{padding:24px 28px 4px}h1{margin:0;font-size:24px}.sub{color:#9aa0a8}
section{padding:12px 28px}h2{font-size:18px;margin:14px 0 10px}
.row{display:flex;gap:16px;overflow-x:auto;padding-bottom:8px}
figure{margin:0;flex:0 0 240px;background:#1f2228;border:1px solid #30343b;border-radius:14px;padding:10px}
figure img{width:100%;border-radius:8px;display:block;cursor:zoom-in}figure img.wide{flex-basis:auto}
figcaption{font-size:13px;color:#c4c8ce;margin-top:8px}.n{color:#9aa0a8;font-weight:600;margin-right:4px}
dialog{border:0;padding:0;background:transparent}dialog img{max-height:94vh;max-width:94vw}dialog::backdrop{background:#000d}
</style></head><body><header><h1>agdroid — путь пользователя</h1>
<div class="sub">С первой установки до сессий. Вымышленные данные; экраны до хоста — настоящий MainActivity на чистых настройках</div></header>"""]
n = 0
for title, shots in STEPS:
    out.append(f"<section><h2>{e(title)}</h2><div class=row>")
    for rel, cap in shots:
        src = img(rel)
        if not src:
            continue
        n += 1
        out.append(f'<figure><img src="{src}" alt="" onclick="this.closest(\'body\').querySelector(\'dialog img\').src=this.src;document.querySelector(\'dialog\').showModal()"><figcaption><span class=n>{n}.</span>{e(cap)}</figcaption></figure>')
    out.append("</div></section>")
out.append('<dialog onclick="this.close()"><img alt=""></dialog></body></html>')
(J / "index.html").write_text("".join(out))
print(J / "index.html")
