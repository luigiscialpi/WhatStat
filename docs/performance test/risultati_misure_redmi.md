# Risultati misure Redmi

## Contesto

| Voce | Valore |
|---|---|
| Dispositivo | Redmi Note 9 Pro |
| Android | ro.build.version.release=12, SDK=31 |
| Build device | Redmi/joyeuse_global/joyeuse:10/QKQ1.191215.002/V11.0.5.0.QJZMIXM:user/release-keys |
| Branch / commit | perf-all / c420d99e |
| Pacchetto | it.luigiscialpi.chatstat.debug |
| Database estratto iniziale | 707,080,192 byte (674 MiB) |
| Messaggi | 1,145,405 |
| File media | 40,681 |
| Spazio libero riportato da df -h /data | 5.9G su 105G |
| File db dopo gli indici | 796 MiB, da db.open_files durante M2 |
| Build | compileDebugKotlin + ktlintCheck passati; installDebug passata |

Il valore Android ha una discrepanza. Le proprieta' riportano Android 12 / SDK 31. Il fingerprint contiene Android 10. Va verificata la ROM prima di confrontare altri device.

Il telefono e' rimasto collegato all'alimentazione. Wi-Fi e dati mobili spenti. Risparmio energetico spento. WhatsApp fermato prima dei blocchi. Batteria tra 87% e 92%. Temperatura osservata tra 30.0 e 34.1 C.

Il database e' rimasto sul telefono. I log riportati contengono conteggi, chat id e tempi; nessun testo o JID.

Il comando per svuotare la cache kernel e' fallito in ogni tentativo:

    /system/bin/sh: can't create /proc/sys/vm/drop_caches: Permission denied

Quindi M1 run 1-3 non sono cache fredde verificate. M3 variante fredda non e' stata eseguita. Le letture restano valide come tempi osservati senza cache drop.

La patch 0001-test-perf-add-debug-timing-logs-for-setup-indexes-media.patch non era presente nel workspace. I file strumentati risultavano gia' staged all'avvio. git apply --check non ha potuto trovare il file. Non ho eseguito git apply -R per non rimuovere modifiche staged preesistenti. Nessuna modifica applicativa o commit creati. Questo report e' nuovo.

## M1 - Avvio analisi Root

Blocco iniziale: batteria 87% -> 91%; temperatura 30.0 -> 32.0 C. Ogni run ha eseguito pm clear. Il tentativo drop_caches e' fallito.

| Step | Run 1 | Run 2 | Run 3 | Mediana | Caldo |
|---|---:|---:|---:|---:|---:|
| setup.root | 76 | 70 | 79 | 76 | 69 |
| extract.discover | 51 | 48 | 45 | 48 | 51 |
| setup.extract | 33,252 | 33,500 | 31,897 | 33,252 | 36,034 |
| db.open_files | 78 | 56 | 60 | 60 | 73 |
| db.indexes_total | 12,577 | 12,549 | 12,851 | 12,577 | 12,692 |
| setup.db_open | 12,662 | 12,609 | 12,916 | 12,662 | 12,775 |
| setup.signature_cache | 117 | 84 | 94 | 94 | 85 |
| setup.total | 46,109 | 46,265 | 44,987 | 46,109 | 48,963 |

Il run caldo ha eseguito pm clear, senza tentare drop_caches. Batteria 91% -> 91%; temperatura 33.8 -> 34.1 C.

Controllo somma setup.total:

| Run | root + extract + db_open + signature | setup.total | Scarto |
|---|---:|---:|---:|
| 1 | 46,107 | 46,109 | +2 |
| 2 | 46,263 | 46,265 | +2 |
| 3 | 44,986 | 44,987 | +1 |
| Caldo | 48,963 | 48,963 | 0 |

Copie file. MB/s usa byte / millisecondi / 1000.

| File | Byte | Run 1 ms / MB/s | Run 2 ms / MB/s | Run 3 ms / MB/s | Caldo ms / MB/s |
|---|---:|---:|---:|---:|---:|
| msgstore.db-wal | 524,288 | 47 / 11.2 | 47 / 11.2 | 59 / 8.9 | 48 / 10.9 |
| msgstore.db-shm | 32,768 | 39 / 0.8 | 37 / 0.9 | 34 / 1.0 | 40 / 0.8 |
| msgstore.db | 707,080,192 | 9,233 / 76.6 | 8,705 / 81.2 | 7,924 / 89.2 | 9,761 / 72.4 |
| wa.db-wal | 524,288 | 41 / 12.8 | 43 / 12.2 | 83 / 6.3 | 43 / 12.2 |
| wa.db-shm | 32,768 | 38 / 0.9 | 43 / 0.8 | 43 / 0.8 | 37 / 0.9 |
| wa.db | 2,953,216 | 79 / 37.4 | 78 / 37.9 | 65 / 45.4 | 72 / 41.0 |

Avatar: tutti i run hanno count=570 e listed=570.

| Run | extract.avatars ms | extract.avatars_total ms | extract.live_total ms |
|---|---:|---:|---:|
| 1 | 23,619 | 23,701 | 33,250 |
| 2 | 24,374 | 24,480 | 33,500 |
| 3 | 23,532 | 23,622 | 31,896 |
| Caldo | 25,843 | 25,959 | 36,032 |

Indici, ms. Ordine identico ai log grezzi.

| Indice | Run 1 | Run 2 | Run 3 | Mediana | Caldo |
|---|---:|---:|---:|---:|---:|
| idx_message_chat_type_ts | 2,235 | 2,177 | 2,409 | 2,235 | 2,260 |
| idx_message_chat_type_from | 1,924 | 1,963 | 1,903 | 1,924 | 1,795 |
| idx_message_sender_jid | 1,652 | 1,625 | 1,611 | 1,652 | 1,653 |
| idx_message_media_row | 213 | 196 | 207 | 207 | 189 |
| idx_addon_media_row | 2 | 3 | 4 | 3 | 2 |
| idx_chat_jid | 4 | 4 | 4 | 4 | 5 |
| idx_call_log_jid | 5 | 5 | 6 | 5 | 6 |
| idx_message_chat_text | 1,491 | 1,449 | 1,569 | 1,491 | 1,599 |
| idx_message_type_ts | 1,589 | 1,712 | 1,726 | 1,712 | 1,646 |
| idx_message_cover_global | 1,601 | 1,567 | 1,591 | 1,591 | 1,657 |
| idx_message_cover_chat | 1,860 | 1,843 | 1,819 | 1,843 | 1,879 |

M1b: riavvio senza pm clear. Dashboard caricata. Non e' stato emesso db.indexes_total; quindi il valore zero atteso non e' stato misurato direttamente. Dashboard: 1,145,405 messaggi e 40,681 file media.

### Log grezzi M1

~~~text
Run 1
setup.root ms=76
extract.discover ms=51
extract.copy file=msgstore.db-wal bytes=524288 ms=47
extract.copy file=msgstore.db-shm bytes=32768 ms=39
extract.copy file=msgstore.db bytes=707080192 ms=9233
extract.copy file=wa.db-wal bytes=524288 ms=41
extract.copy file=wa.db-shm bytes=32768 ms=38
extract.copy file=wa.db bytes=2953216 ms=79
extract.avatars count=570 listed=570 ms=23619
extract.avatars_total ms=23701
extract.live_total ms=33250
setup.extract ms=33252 live=true
db.open_files ms=78 sizeMb=674
db.index idx_message_chat_type_ts=2235
db.index idx_message_chat_type_from=1924
db.index idx_message_sender_jid=1652
db.index idx_message_media_row=213
db.index idx_addon_media_row=2
db.index idx_chat_jid=4
db.index idx_call_log_jid=5
db.index idx_message_chat_text=1491
db.index idx_message_type_ts=1589
db.index idx_message_cover_global=1601
db.index idx_message_cover_chat=1860
db.indexes_total ms=12577 failed=0
db.open_total ms=12655
setup.db_open ms=12662
setup.signature_cache ms=117
setup.total ms=46109

Run 2
setup.root ms=70
extract.discover ms=48
extract.copy file=msgstore.db-wal bytes=524288 ms=47
extract.copy file=msgstore.db-shm bytes=32768 ms=37
extract.copy file=msgstore.db bytes=707080192 ms=8705
extract.copy file=wa.db-wal bytes=524288 ms=43
extract.copy file=wa.db-shm bytes=32768 ms=43
extract.copy file=wa.db bytes=2953216 ms=78
extract.avatars count=570 listed=570 ms=24374
extract.avatars_total ms=24480
extract.live_total ms=33500
setup.extract ms=33500 live=true
db.open_files ms=56 sizeMb=674
db.index idx_message_chat_type_ts=2177
db.index idx_message_chat_type_from=1963
db.index idx_message_sender_jid=1625
db.index idx_message_media_row=196
db.index idx_addon_media_row=3
db.index idx_chat_jid=4
db.index idx_call_log_jid=5
db.index idx_message_chat_text=1449
db.index idx_message_type_ts=1712
db.index idx_message_cover_global=1567
db.index idx_message_cover_chat=1843
db.indexes_total ms=12549 failed=0
db.open_total ms=12605
setup.db_open ms=12609
setup.signature_cache ms=84
setup.total ms=46265

Run 3
setup.root ms=79
extract.discover ms=45
extract.copy file=msgstore.db-wal bytes=524288 ms=59
extract.copy file=msgstore.db-shm bytes=32768 ms=34
extract.copy file=msgstore.db bytes=707080192 ms=7924
extract.copy file=wa.db-wal bytes=524288 ms=83
extract.copy file=wa.db-shm bytes=32768 ms=43
extract.copy file=wa.db bytes=2953216 ms=65
extract.avatars count=570 listed=570 ms=23532
extract.avatars_total ms=23622
extract.live_total ms=31896
setup.extract ms=31897 live=true
db.open_files ms=60 sizeMb=674
db.index idx_message_chat_type_ts=2409
db.index idx_message_chat_type_from=1903
db.index idx_message_sender_jid=1611
db.index idx_message_media_row=207
db.index idx_addon_media_row=4
db.index idx_chat_jid=4
db.index idx_call_log_jid=6
db.index idx_message_chat_text=1569
db.index idx_message_type_ts=1726
db.index idx_message_cover_global=1591
db.index idx_message_cover_chat=1819
db.indexes_total ms=12851 failed=0
db.open_total ms=12912
setup.db_open ms=12916
setup.signature_cache ms=94
setup.total ms=44987

Run caldo
setup.root ms=69
extract.discover ms=51
extract.copy file=msgstore.db-wal bytes=524288 ms=48
extract.copy file=msgstore.db-shm bytes=32768 ms=40
extract.copy file=msgstore.db bytes=707080192 ms=9761
extract.copy file=wa.db-wal bytes=524288 ms=43
extract.copy file=wa.db-shm bytes=32768 ms=37
extract.copy file=wa.db bytes=2953216 ms=72
extract.avatars count=570 listed=570 ms=25843
extract.avatars_total ms=25959
extract.live_total ms=36032
setup.extract ms=36034 live=true
db.open_files ms=73 sizeMb=674
db.index name=idx_message_chat_type_ts ms=2260
db.index name=idx_message_chat_type_from ms=1795
db.index name=idx_message_sender_jid ms=1653
db.index name=idx_message_media_row ms=189
db.index name=idx_addon_media_row ms=2
db.index name=idx_chat_jid ms=5
db.index name=idx_call_log_jid ms=6
db.index name=idx_message_chat_text ms=1599
db.index name=idx_message_type_ts ms=1646
db.index name=idx_message_cover_global ms=1657
db.index name=idx_message_cover_chat ms=1879
db.indexes_total ms=12692 failed=0
db.open_total ms=12766
setup.db_open ms=12775
setup.signature_cache ms=85
setup.total ms=48963
~~~

## M2 - Galleria media

M2 recapture: batteria 92%; temperatura 33.8 -> 33.5 C. Il kernel non e' stato svuotato.

### Chat grande, chat=80, raw=8,841, kept=7,525

Prima apertura, source=find.

| Run | find ms | save ms | SQL ms | index ms | total ms | gallery VM ms |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 2,816 | 109 | 378 | 2,926 | 3,439 | 3,500 |
| 2 | 878 | 119 | 385 | 998 | 1,480 | 1,549 |
| 3 | 623 | 107 | 394 | 731 | 1,202 | 1,261 |
| Mediana | 878 | 109 | 385 | 998 | 1,480 | 1,549 |

### Riapertura, source=memory

| Run | entries | memory ms | SQL ms | total ms | gallery VM ms |
|---|---:|---:|---:|---:|---:|
| 1 | 35,010 | 0 | 385 | 461 | 540 |
| 2 | 35,010 | 0 | 379 | 452 | 501 |
| 3 | 35,010 | 0 | 364 | 436 | 442 |
| Mediana | 35,010 | 0 | 379 | 452 | 501 |

### Riapertura dopo force-stop, source=disk

| Run | entries | disk ms | SQL ms | total ms | gallery VM ms |
|---|---:|---:|---:|---:|---:|
| 1 | 35,010 | 102 | 387 | 569 | 666 |
| 2 | 35,010 | 108 | 386 | 583 | 650 |
| 3 | 35,010 | 108 | 388 | 580 | 651 |
| Mediana | 35,010 | 108 | 387 | 580 | 651 |

### Chat piccola, chat=73, raw=235, kept=193, source=probe

| Run | probe ms | SQL ms | index ms | total ms | gallery VM ms |
|---|---:|---:|---:|---:|---:|
| 1 | 5,845 | 18 | 5,846 | 5,882 | 5,969 |
| 2 | 6,050 | 9 | 6,050 | 6,071 | 6,145 |
| 3 | 5,967 | 6 | 5,968 | 5,981 | 6,068 |
| Mediana | 5,967 | 9 | 5,968 | 5,981 | 6,068 |

### Log grezzi M2

~~~text
Grande find run 1
media.index source=none ms=0
media.index source=none ms=0
media.index source=find entries=35010 ms=2816
media.index save_ms=109
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=378 index_ms=2926 total_ms=3439
media.gallery_vm files=7525 ms=3500

Grande find run 2
media.index source=none ms=0
media.index source=none ms=0
media.index source=find entries=35010 ms=878
media.index save_ms=119
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=385 index_ms=998 total_ms=1480
media.gallery_vm files=7525 ms=1549

Grande find run 3
media.index source=none ms=0
media.index source=none ms=0
media.index source=find entries=35010 ms=623
media.index save_ms=107
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=394 index_ms=731 total_ms=1202
media.gallery_vm files=7525 ms=1261

Grande memory run 1
media.index source=memory entries=35010 ms=0
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=385 index_ms=0 total_ms=461
media.gallery_vm files=7525 ms=540

Grande memory run 2
media.index source=memory entries=35010 ms=0
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=379 index_ms=0 total_ms=452
media.gallery_vm files=7525 ms=501

Grande memory run 3
media.index source=memory entries=35010 ms=0
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=364 index_ms=0 total_ms=436
media.gallery_vm files=7525 ms=442

Grande disk run 1
media.index source=disk entries=35010 ms=102
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=387 index_ms=0 total_ms=569
media.gallery_vm files=7525 ms=666

Grande disk run 2
media.index source=disk entries=35010 ms=108
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=386 index_ms=0 total_ms=583
media.gallery_vm files=7525 ms=650

Grande disk run 3
media.index source=disk entries=35010 ms=108
media.files chat=80 hasJid=false raw=8841 kept=7525 sql_ms=388 index_ms=0 total_ms=580
media.gallery_vm files=7525 ms=651

Piccola probe run 1
media.index source=none ms=1
media.index source=probe raw=235 found=193 ms=5845
media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=18 index_ms=5846 total_ms=5882
media.gallery_vm files=193 ms=5969

Piccola probe run 2
media.index source=none ms=1
media.index source=probe raw=235 found=193 ms=6050
media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=9 index_ms=6050 total_ms=6071
media.gallery_vm files=193 ms=6145

Piccola probe run 3
media.index source=none ms=0
media.index source=probe raw=235 found=193 ms=5967
media.files chat=73 hasJid=false raw=235 kept=193 sql_ms=6 index_ms=5968 total_ms=5981
media.gallery_vm files=193 ms=6068
~~~

## M3 - Link e domini

Batteria 91%; temperatura 33.5 -> 33.9 C. Cache statistiche root azzerata prima di ogni run, cancellando stats_cache_root.preferences_pb. Database conservato. Nessun drop_caches.

parse_ms misura Kotlin in build Debug; puo' risultare sovrastimato rispetto a Release.

| Query | Run 1 | Run 2 | Run 3 | Mediana |
|---|---:|---:|---:|---:|
| chat=80, link_stats_by_sender, rows=12, sql_ms | 5,474 | 5,406 | 5,550 | 5,474 |
| chat=80, top_domains, texts=6,792, sql_ms | 1,031 | 1,045 | 1,054 | 1,045 |
| chat=80, top_domains, parse_ms | 1,022 | 309 | 313 | 313 |
| globale, link_stats, rows=20, sql_ms | 4,173 | 4,167 | 4,206 | 4,173 |
| globale, top_domains, texts=11,957, sql_ms | 2,674 | 2,653 | 2,659 | 2,659 |
| globale, top_domains, parse_ms | 1,760 | 486 | 531 | 531 |

Variante fredda: NON ESEGUITO, per tutti e tre i run. drop_caches ha dato Permission denied.

### Log grezzi M3

~~~text
Run 1, chat
media.link_stats_by_sender chat=80 rows=12 sql_ms=5474
media.top_domains chat=80 hasJid=false texts=6792 sql_ms=1031 parse_ms=1022
Run 1, globale
media.link_stats chat=null rows=20 sql_ms=4173
media.top_domains chat=null hasJid=false texts=11957 sql_ms=2674 parse_ms=1760

Run 2, chat
media.link_stats_by_sender chat=80 rows=12 sql_ms=5406
media.top_domains chat=80 hasJid=false texts=6792 sql_ms=1045 parse_ms=309
Run 2, globale
media.link_stats chat=null rows=20 sql_ms=4167
media.top_domains chat=null hasJid=false texts=11957 sql_ms=2653 parse_ms=486

Run 3, chat
media.link_stats_by_sender chat=80 rows=12 sql_ms=5550
media.top_domains chat=80 hasJid=false texts=6792 sql_ms=1054 parse_ms=313
Run 3, globale
media.link_stats chat=null rows=20 sql_ms=4206
media.top_domains chat=null hasJid=false texts=11957 sql_ms=2659 parse_ms=531
~~~

## M4 - Piani SQLite

NON ESEGUITO. adb shell su -c 'which sqlite3' non ha trovato un binario. Il database non e' stato copiato fuori dal telefono.

## M5

NON RIPETUTO, come richiesto dal brief.
