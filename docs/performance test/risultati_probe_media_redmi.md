# Misura in-app del probe media

## Condizioni

- Data: 2026-12-04.
- Dispositivo: Redmi Note 9 Pro, Android 12 / API 31.
- Build: Debug, commit `5e4d3310`, strumentazione `ChatStatPerf` presente.
- A: probe con `printf`. B: patch temporanea con `echo`; rimossa dopo le misure.
- Sessione Root e database mantenuti. Nessun `pm clear`; indice media su disco rimosso prima di ogni run.
- WhatsApp fermato; Wi-Fi e dati disattivati; risparmio energetico disattivato; schermo acceso.
- Batteria e temperatura: A 100%, 27,6 -> 28,3 C; B 100%, 28,4 -> 28,8 C.
- La build installata inizialmente precedeva il commit di riferimento: ricompilata e reinstallata prima di A. Wi-Fi e dati ripristinati al termine.
- DB rimasto sul telefono; nessun nome di file media nel report.

## Risultati

Chat 73. Tempi in millisecondi.

| Misura | A1 | A2 | A3 | Mediana A | B1 | B2 | B3 | Mediana B |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `source=probe` | 6763 | 5808 | 5664 | 5808 | 59 | 45 | 29 | 45 |
| `index_ms` | 6764 | 5810 | 5665 | 5810 | 59 | 45 | 31 | 45 |
| `sql_ms` | 163 | 15 | 30 | 30 | 11 | 20 | 22 | 20 |
| `total_ms` | 6943 | 5846 | 5710 | 5846 | 84 | 75 | 60 | 75 |
| `media.gallery_vm` | 7025 | 5929 | 5813 | 5929 | 178 | 162 | 147 | 162 |
| `raw / found / kept` | 235 / 193 / 193 | 235 / 193 / 193 | 235 / 193 / 193 | 235 / 193 / 193 | 235 / 193 / 193 | 235 / 193 / 193 | 235 / 193 / 193 | 235 / 193 / 193 |

Misurato: mediana probe da 5808 a 45 ms. Il primo run A e' piu' lento degli altri e viene mantenuto.

Correttezza: conteggi identici in tutti i run. Il proprietario ha verificato manualmente la galleria dopo la patch e conferma che i media sono corretti. La verifica dell'identita' dei file non e' automatizzata.

Ipotesi: il costo del processo esterno `printf` e' il principale collo di bottiglia. Il confronto non isola altre possibili differenze tra i blocchi.

Test diagnostico isolato: NON ESEGUITO, perche' la mediana B e' inferiore a 1000 ms.

Test facoltativo avatar e cancellazione sessione: NON ESEGUITO.

## Log grezzi

Righe `ChatStatPerf` originali, senza riformattazione.

### A1

```text
--------- beginning of main
12-04 12:11:49.201 I/ChatStatPerf(10706): db.open_files ms=63 sizeMb=796
12-04 12:11:49.215 I/ChatStatPerf(10706): db.index name=idx_message_chat_type_ts ms=14
12-04 12:11:49.228 I/ChatStatPerf(10706): db.index name=idx_message_chat_type_from ms=12
12-04 12:11:49.241 I/ChatStatPerf(10706): db.index name=idx_message_sender_jid ms=13
12-04 12:11:49.254 I/ChatStatPerf(10706): db.index name=idx_message_media_row ms=13
12-04 12:11:49.267 I/ChatStatPerf(10706): db.index name=idx_addon_media_row ms=13
12-04 12:11:49.280 I/ChatStatPerf(10706): db.index name=idx_chat_jid ms=13
12-04 12:11:49.292 I/ChatStatPerf(10706): db.index name=idx_call_log_jid ms=13
12-04 12:11:49.305 I/ChatStatPerf(10706): db.index name=idx_message_chat_text ms=12
12-04 12:11:49.318 I/ChatStatPerf(10706): db.index name=idx_message_type_ts ms=12
12-04 12:11:49.331 I/ChatStatPerf(10706): db.index name=idx_message_cover_global ms=13
12-04 12:11:49.343 I/ChatStatPerf(10706): db.index name=idx_message_cover_chat ms=12
12-04 12:11:49.344 I/ChatStatPerf(10706): db.indexes_total ms=143 failed=0
12-04 12:11:49.344 I/ChatStatPerf(10706): db.open_total ms=206
12-04 12:14:09.951 I/ChatStatPerf(10706): media.index source=none ms=1
12-04 12:14:16.878 I/ChatStatPerf(10706): media.index source=probe raw=235 found=193 ms=6763
12-04 12:14:16.882 I/ChatStatPerf(10706): media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=163 index_ms=6764 total_ms=6943
12-04 12:14:16.884 I/ChatStatPerf(10706): media.gallery_vm files=193 ms=7025
```

### A2

```text
--------- beginning of main
12-04 12:14:32.522 I/ChatStatPerf(11675): db.open_files ms=32 sizeMb=796
12-04 12:14:32.536 I/ChatStatPerf(11675): db.index name=idx_message_chat_type_ts ms=13
12-04 12:14:32.549 I/ChatStatPerf(11675): db.index name=idx_message_chat_type_from ms=13
12-04 12:14:32.562 I/ChatStatPerf(11675): db.index name=idx_message_sender_jid ms=13
12-04 12:14:32.575 I/ChatStatPerf(11675): db.index name=idx_message_media_row ms=13
12-04 12:14:32.588 I/ChatStatPerf(11675): db.index name=idx_addon_media_row ms=13
12-04 12:14:32.601 I/ChatStatPerf(11675): db.index name=idx_chat_jid ms=12
12-04 12:14:32.615 I/ChatStatPerf(11675): db.index name=idx_call_log_jid ms=14
12-04 12:14:32.628 I/ChatStatPerf(11675): db.index name=idx_message_chat_text ms=13
12-04 12:14:32.641 I/ChatStatPerf(11675): db.index name=idx_message_type_ts ms=13
12-04 12:14:32.655 I/ChatStatPerf(11675): db.index name=idx_message_cover_global ms=14
12-04 12:14:32.669 I/ChatStatPerf(11675): db.index name=idx_message_cover_chat ms=14
12-04 12:14:32.669 I/ChatStatPerf(11675): db.indexes_total ms=146 failed=0
12-04 12:14:32.669 I/ChatStatPerf(11675): db.open_total ms=179
12-04 12:14:39.567 I/ChatStatPerf(11675): media.index source=none ms=0
12-04 12:14:45.391 I/ChatStatPerf(11675): media.index source=probe raw=235 found=193 ms=5808
12-04 12:14:45.409 I/ChatStatPerf(11675): media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=15 index_ms=5810 total_ms=5846
12-04 12:14:45.432 I/ChatStatPerf(11675): media.gallery_vm files=193 ms=5929
```

### A3

```text
--------- beginning of main
12-04 12:14:58.363 I/ChatStatPerf(12155): db.open_files ms=28 sizeMb=796
12-04 12:14:58.377 I/ChatStatPerf(12155): db.index name=idx_message_chat_type_ts ms=13
12-04 12:14:58.390 I/ChatStatPerf(12155): db.index name=idx_message_chat_type_from ms=13
12-04 12:14:58.403 I/ChatStatPerf(12155): db.index name=idx_message_sender_jid ms=13
12-04 12:14:58.416 I/ChatStatPerf(12155): db.index name=idx_message_media_row ms=13
12-04 12:14:58.428 I/ChatStatPerf(12155): db.index name=idx_addon_media_row ms=12
12-04 12:14:58.441 I/ChatStatPerf(12155): db.index name=idx_chat_jid ms=12
12-04 12:14:58.454 I/ChatStatPerf(12155): db.index name=idx_call_log_jid ms=13
12-04 12:14:58.467 I/ChatStatPerf(12155): db.index name=idx_message_chat_text ms=13
12-04 12:14:58.480 I/ChatStatPerf(12155): db.index name=idx_message_type_ts ms=13
12-04 12:14:58.492 I/ChatStatPerf(12155): db.index name=idx_message_cover_global ms=12
12-04 12:14:58.505 I/ChatStatPerf(12155): db.index name=idx_message_cover_chat ms=13
12-04 12:14:58.505 I/ChatStatPerf(12155): db.indexes_total ms=141 failed=0
12-04 12:14:58.505 I/ChatStatPerf(12155): db.open_total ms=170
12-04 12:15:05.278 I/ChatStatPerf(12155): media.index source=none ms=1
12-04 12:15:10.972 I/ChatStatPerf(12155): media.index source=probe raw=235 found=193 ms=5664
12-04 12:15:10.982 I/ChatStatPerf(12155): media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=30 index_ms=5665 total_ms=5710
12-04 12:15:11.010 I/ChatStatPerf(12155): media.gallery_vm files=193 ms=5813
```

### B1

```text
--------- beginning of main
12-04 12:15:50.043 I/ChatStatPerf(12782): db.open_files ms=35 sizeMb=796
12-04 12:15:50.057 I/ChatStatPerf(12782): db.index name=idx_message_chat_type_ts ms=13
12-04 12:15:50.069 I/ChatStatPerf(12782): db.index name=idx_message_chat_type_from ms=12
12-04 12:15:50.082 I/ChatStatPerf(12782): db.index name=idx_message_sender_jid ms=12
12-04 12:15:50.095 I/ChatStatPerf(12782): db.index name=idx_message_media_row ms=13
12-04 12:15:50.107 I/ChatStatPerf(12782): db.index name=idx_addon_media_row ms=12
12-04 12:15:50.120 I/ChatStatPerf(12782): db.index name=idx_chat_jid ms=12
12-04 12:15:50.133 I/ChatStatPerf(12782): db.index name=idx_call_log_jid ms=13
12-04 12:15:50.146 I/ChatStatPerf(12782): db.index name=idx_message_chat_text ms=13
12-04 12:15:50.159 I/ChatStatPerf(12782): db.index name=idx_message_type_ts ms=13
12-04 12:15:50.172 I/ChatStatPerf(12782): db.index name=idx_message_cover_global ms=13
12-04 12:15:50.184 I/ChatStatPerf(12782): db.index name=idx_message_cover_chat ms=12
12-04 12:15:50.185 I/ChatStatPerf(12782): db.indexes_total ms=141 failed=0
12-04 12:15:50.185 I/ChatStatPerf(12782): db.open_total ms=177
12-04 12:16:01.809 I/ChatStatPerf(12782): media.index source=none ms=0
12-04 12:16:01.880 I/ChatStatPerf(12782): media.index source=probe raw=235 found=193 ms=59
12-04 12:16:01.884 I/ChatStatPerf(12782): media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=11 index_ms=59 total_ms=84
12-04 12:16:01.899 I/ChatStatPerf(12782): media.gallery_vm files=193 ms=178
```

### B2

```text
--------- beginning of main
12-04 12:16:36.926 I/ChatStatPerf(13089): db.open_files ms=29 sizeMb=796
12-04 12:16:36.940 I/ChatStatPerf(13089): db.index name=idx_message_chat_type_ts ms=14
12-04 12:16:36.954 I/ChatStatPerf(13089): db.index name=idx_message_chat_type_from ms=14
12-04 12:16:36.967 I/ChatStatPerf(13089): db.index name=idx_message_sender_jid ms=13
12-04 12:16:36.981 I/ChatStatPerf(13089): db.index name=idx_message_media_row ms=14
12-04 12:16:36.993 I/ChatStatPerf(13089): db.index name=idx_addon_media_row ms=12
12-04 12:16:37.006 I/ChatStatPerf(13089): db.index name=idx_chat_jid ms=13
12-04 12:16:37.019 I/ChatStatPerf(13089): db.index name=idx_call_log_jid ms=13
12-04 12:16:37.032 I/ChatStatPerf(13089): db.index name=idx_message_chat_text ms=13
12-04 12:16:37.046 I/ChatStatPerf(13089): db.index name=idx_message_type_ts ms=14
12-04 12:16:37.058 I/ChatStatPerf(13089): db.index name=idx_message_cover_global ms=12
12-04 12:16:37.071 I/ChatStatPerf(13089): db.index name=idx_message_cover_chat ms=13
12-04 12:16:37.071 I/ChatStatPerf(13089): db.indexes_total ms=145 failed=0
12-04 12:16:37.071 I/ChatStatPerf(13089): db.open_total ms=175
12-04 12:16:43.410 I/ChatStatPerf(13089): media.index source=none ms=0
12-04 12:16:43.476 I/ChatStatPerf(13089): media.index source=probe raw=235 found=193 ms=45
12-04 12:16:43.482 I/ChatStatPerf(13089): media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=20 index_ms=45 total_ms=75
12-04 12:16:43.510 I/ChatStatPerf(13089): media.gallery_vm files=193 ms=162
```

### B3

```text
--------- beginning of main
12-04 12:16:57.751 I/ChatStatPerf(13359): db.open_files ms=35 sizeMb=796
12-04 12:16:57.765 I/ChatStatPerf(13359): db.index name=idx_message_chat_type_ts ms=13
12-04 12:16:57.778 I/ChatStatPerf(13359): db.index name=idx_message_chat_type_from ms=13
12-04 12:16:57.791 I/ChatStatPerf(13359): db.index name=idx_message_sender_jid ms=13
12-04 12:16:57.803 I/ChatStatPerf(13359): db.index name=idx_message_media_row ms=12
12-04 12:16:57.816 I/ChatStatPerf(13359): db.index name=idx_addon_media_row ms=12
12-04 12:16:57.829 I/ChatStatPerf(13359): db.index name=idx_chat_jid ms=13
12-04 12:16:57.841 I/ChatStatPerf(13359): db.index name=idx_call_log_jid ms=13
12-04 12:16:57.854 I/ChatStatPerf(13359): db.index name=idx_message_chat_text ms=12
12-04 12:16:57.867 I/ChatStatPerf(13359): db.index name=idx_message_type_ts ms=13
12-04 12:16:57.880 I/ChatStatPerf(13359): db.index name=idx_message_cover_global ms=13
12-04 12:16:57.893 I/ChatStatPerf(13359): db.index name=idx_message_cover_chat ms=13
12-04 12:16:57.893 I/ChatStatPerf(13359): db.indexes_total ms=141 failed=0
12-04 12:16:57.893 I/ChatStatPerf(13359): db.open_total ms=177
12-04 12:17:03.611 I/ChatStatPerf(13359): media.index source=none ms=0
12-04 12:17:03.663 I/ChatStatPerf(13359): media.index source=probe raw=235 found=193 ms=29
12-04 12:17:03.667 I/ChatStatPerf(13359): media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=22 index_ms=31 total_ms=60
12-04 12:17:03.692 I/ChatStatPerf(13359): media.gallery_vm files=193 ms=147
```
