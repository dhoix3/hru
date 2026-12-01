# Откуда картинка и звук

Всё взято с Wikimedia Commons и вшито прямо в `HryuPc.exe` (при сборке
`build.ps1` подхватывает файлы из `assets/`).

| Файл | Что это | Автор | Лицензия | Источник |
| --- | --- | --- | --- | --- |
| `assets/pig.jpg` | фото поросёнка на закате | Basile Morin | CC BY-SA 4.0 | [Standing piglet at golden hour in Don Det Laos](https://commons.wikimedia.org/wiki/File:Standing_piglet_at_golden_hour_in_Don_Det_Laos.jpg) |
| `assets/oink1.wav` | хрюк | erdie | CC BY 3.0 | [Pig grunt - Erdie.ogg](https://commons.wikimedia.org/wiki/File:Pig_grunt_-_Erdie.ogg) |
| `assets/oink2.wav`, `oink3.wav` | хрюки | Secretlondon | CC BY-SA 3.0 | [Mudchute pig 1.ogg](https://commons.wikimedia.org/wiki/File:Mudchute_pig_1.ogg), [Mudchute pig 2.ogg](https://commons.wikimedia.org/wiki/File:Mudchute_pig_2.ogg) |
| `assets/oink4.wav` | короткий хрюк | Secretlondon | CC BY-SA 3.0 | [Mudchute pig 3.ogg](https://commons.wikimedia.org/wiki/File:Mudchute_pig_3.ogg) |
| `assets/oink5.wav` … `oink8.wav` | четыре фрагмента длинной записи | stilgar | Public domain | [Man grunts like pig.ogg](https://commons.wikimedia.org/wiki/File:Man_grunts_like_pig.ogg) |

Исходные загрузки лежат в `media-src/` — оттуда они нарезаны и нормализованы
через `ffmpeg` в 22050 Гц, моно, 16 бит (именно так их проще всего проигрывать
через `PlaySound`).

CC BY-SA требует указывать автора при распространении — этот файл и есть такое
указание. Если раздаёшь exe кому-то ещё, оставь рядом `CREDITS.md`.