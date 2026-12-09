# Misura RootFileFetcher.copyToCache sul Redmi

## Condizioni

- 2026-12-09; Redmi Note 9 Pro, Android 12 / API 31; build Debug `0826e2ee` con patch temporanea `0001-test-perf-add-debug-timing-logs-to-rootfilefetcher-copytocache.patch`.
- Database e sessione Root conservati sul telefono. Nessun `pm clear`; indice media ricreato prima delle misure con autorizzazione del proprietario, poi conservato.
- La chat piu' grande e' la 80: verifica SQL in sola lettura sul telefono, 429.972 messaggi. Galleria aperta dalla classifica Media globale.
- WhatsApp fermato; Wi-Fi e dati spenti; risparmio energetico spento; schermo acceso. Tre scroll per run, dopo 15 s di attesa iniziale; attesa finale 10 s.
- Deviazione dal protocollo: gli inizi degli scroll sono distanziati di circa 4,7 s, anziche' 4 s; i 4 s di attesa seguono ogni swipe.
- S1: batteria 93% -> 94%, temperatura 24,4 -> 24,6 C. S2: 94% -> 95%, 24,6 -> 24,8 C. S3: 95% -> 95%, 24,8 -> 24,9 C. Diagnostico: 96%, 24,9 C prima e dopo.
- Inizio S1: cache miniature svuotata prima di ogni run, 0 file e 0 KiB. Inizio S2: 51 file, 12.324 KiB. Inizio S3: 2.600 file dummy, 260.000 KiB; primo `trim` 2.603 file, 260.790 KiB, perche' erano gia' iniziate copie concorrenti.
- Fine S1: 48 / 42 / 51 file, 11.836 / 10.028 / 12.324 KiB. Fine S2: 51 file e 12.324 KiB per tutti i run. Fine S3, prima della pulizia: 2.488 file, 256.024 KiB. I dummy sono stati rimossi.

## Risultati

Tutti i `rootcp.hit` e `rootcp.miss` sono `kind=image`. Per `video` e `other`: zero hit, zero miss riusciti e zero miss falliti in ogni run. Le mediane bytes riguardano le copie riuscite. Le righe `rootcp.hit` non contengono `bytes`, `inflight` o `trim_ms`.

La durata della prima schermata va dal primo all'ultimo `rootcp.*` prima del primo scroll. La durata del run va dal primo all'ultimo `rootcp.*`. Sono intervalli tra log, non tempi di rendering dell'ultima miniatura. I log non contengono `media.gallery_vm`; relativo intervallo non disponibile.

### S1 - cache vuota

| Misura | Run 1 | Run 2 | Run 3 | Mediana |
|---|---:|---:|---:|---:|
| Hit image | 0 | 0 | 0 | 0 |
| Miss image riusciti | 48 | 42 | 51 | 48 |
| Miss image falliti | 0 | 0 | 0 | 0 |
| Mediana `cp1_ms`, `inflight=1` | 31 | 26 | 26 | 26 |
| Numero copie `inflight=1` | 19 | 15 | 23 | 19 |
| Mediana byte copiati | 178335,0 | 178335,0 | 178959 | 178335,0 |
| `inflight` massimo | 5 | 5 | 5 | 5 |
| Mediana hit, microsecondi | - | - | - | - |
| Prima schermata, ms | 236 | 261 | 269 | 261 |
| Intero run, ms | 24530 | 24483 | 24533 | 24530 |
| Somma `trim_ms` | 309 | 267 | 381 | 309 |
| Somma `cp_ms`, `inflight=1` | 591 | 399 | 615 | 591 |
| Primo `trim`, file | 2 | 3 | 3 | 3 |
| Ultimo `trim`, file | 48 | 42 | 51 | 48 |

### S2 - cache piena

| Misura | Run 1 | Run 2 | Run 3 | Mediana |
|---|---:|---:|---:|---:|
| Hit image | 42 | 51 | 44 | 44 |
| Miss image riusciti | 0 | 0 | 0 | 0 |
| Miss image falliti | 0 | 0 | 0 | 0 |
| Mediana `cp1_ms`, `inflight=1` | - | - | - | - |
| Numero copie `inflight=1` | 0 | 0 | 0 | 0 |
| Mediana byte copiati | - | - | - | - |
| `inflight` massimo | - | - | - | - |
| Mediana hit, microsecondi | 361,5 | 330 | 300,5 | 330 |
| Prima schermata, ms | 246 | 301 | 253 | 253 |
| Intero run, ms | 24355 | 30310 | 24864 | 24864 |
| Somma `trim_ms` | 0 | 0 | 0 | 0 |
| Somma `cp_ms`, `inflight=1` | 0 | 0 | 0 | 0 |
| Primo `trim`, file | - | - | - | - |
| Ultimo `trim`, file | - | - | - | - |

### S3 - cache vicina al limite

| Misura | Run 1 | Run 2 | Run 3 | Mediana |
|---|---:|---:|---:|---:|
| Hit image | 0 | - | - | - |
| Miss image riusciti | 51 | - | - | - |
| Miss image falliti | 0 | - | - | - |
| Mediana `cp1_ms`, `inflight=1` | 27,5 | - | - | - |
| Numero copie `inflight=1` | 28 | - | - | - |
| Mediana byte copiati | 178959 | - | - | - |
| `inflight` massimo | 6 | - | - | - |
| Mediana hit, microsecondi | - | - | - | - |
| Prima schermata, ms | 783 | - | - | - |
| Intero run, ms | 24934 | - | - | - |
| Somma `trim_ms` | 16614 | - | - | - |
| Somma `cp_ms`, `inflight=1` | 780 | - | - | - |
| Primo `trim`, file | 2603 | - | - | - |
| Ultimo `trim`, file | 2488 | - | - | - |

S3: un solo run. Run 2 e 3 non eseguiti: preparazione dei 2.600 file lenta rispetto al limite facoltativo di cinque minuti. Nessuna mediana su tre run.

Misurato: la durata dell'intero run supera la somma dei `cp_ms` con `inflight=1`. Il confronto non isola attesa fuori dal `cp`: l'intervallo include pause intenzionali tra scroll e copie con `inflight>1`, escluse dalla somma. `inflight>1` indica copie concorrenti; non misura separatamente l'attesa sulla shell. `trim_ms` include anche l'attesa del lock; la somma non rappresenta tempo CPU ne' durata percepita.

Ipotesi: nessuna.

## Diagnostico `cp` isolato

Schermo acceso, 20 file reali sul telefono, stesso insieme nei tre run; una chiamata `cp` per file. Destinazione temporanea sul telefono, rimossa al termine. Tempi totali: 611, 542, 601 ms; per file: 30,55, 27,10, 30,05 ms; mediana 601 ms, 30,05 ms/file. Il ciclo include overhead di shell oltre a `cp`.

## Log grezzi

Righe `ChatStatPerf` originali, senza riformattazione. I marcatori `measurement` identificano tap e scroll.

### S1_run1

```text
--------- beginning of main
12-09 17:41:55.410 17864 17864 I ChatStatPerf: measurement S1 run=1 event=sheet_tap
12-09 17:41:56.556 17649 17751 I ChatStatPerf: rootcp.trim files=2 total_kb=405
12-09 17:41:56.556 17649 17751 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=314405 inflight=1 cp1_ms=34 cp_ms=34 trim_ms=50 total_ms=117
12-09 17:41:56.588 17649 17874 I ChatStatPerf: rootcp.trim files=4 total_kb=926
12-09 17:41:56.589 17649 17874 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100460 inflight=2 cp1_ms=25 cp_ms=25 trim_ms=43 total_ms=69
12-09 17:41:56.590 17649 17717 I ChatStatPerf: rootcp.trim files=4 total_kb=926
12-09 17:41:56.591 17649 17717 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=260913 inflight=1 cp1_ms=48 cp_ms=48 trim_ms=22 total_ms=121
12-09 17:41:56.623 17649 17716 I ChatStatPerf: rootcp.trim files=5 total_kb=1117
12-09 17:41:56.623 17649 17716 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=272755 inflight=3 cp1_ms=55 cp_ms=55 trim_ms=31 total_ms=88
12-09 17:41:56.624 17649 17872 I ChatStatPerf: rootcp.trim files=5 total_kb=1117
12-09 17:41:56.624 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=195616 inflight=3 cp1_ms=65 cp_ms=65 trim_ms=3 total_ms=69
12-09 17:41:56.656 17649 17718 I ChatStatPerf: rootcp.trim files=7 total_kb=1560
12-09 17:41:56.657 17649 17718 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=137980 inflight=4 cp1_ms=88 cp_ms=88 trim_ms=12 total_ms=163
12-09 17:41:56.679 17649 17871 I ChatStatPerf: rootcp.trim files=7 total_kb=1560
12-09 17:41:56.679 17649 17871 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=315843 inflight=4 cp1_ms=78 cp_ms=78 trim_ms=21 total_ms=99
12-09 17:41:56.696 17649 17873 I ChatStatPerf: rootcp.trim files=8 total_kb=1745
12-09 17:41:56.696 17649 17873 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=189923 inflight=3 cp1_ms=73 cp_ms=73 trim_ms=0 total_ms=75
12-09 17:41:56.711 17649 17715 I ChatStatPerf: rootcp.trim files=9 total_kb=2038
12-09 17:41:56.711 17649 17715 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=299276 inflight=4 cp1_ms=88 cp_ms=88 trim_ms=0 total_ms=123
12-09 17:41:56.736 17649 17872 I ChatStatPerf: rootcp.trim files=10 total_kb=2613
12-09 17:41:56.736 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=589502 inflight=4 cp1_ms=87 cp_ms=88 trim_ms=0 total_ms=89
12-09 17:41:56.765 17649 17883 I ChatStatPerf: rootcp.trim files=11 total_kb=2784
12-09 17:41:56.765 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=175159 inflight=4 cp1_ms=90 cp_ms=90 trim_ms=0 total_ms=91
12-09 17:41:56.792 17649 17885 I ChatStatPerf: rootcp.trim files=12 total_kb=2842
12-09 17:41:56.792 17649 17885 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=58633 inflight=5 cp1_ms=111 cp_ms=111 trim_ms=2 total_ms=114
12-09 17:42:10.672 17924 17924 I ChatStatPerf: measurement S1 run=1 event=scroll1
12-09 17:42:11.033 17649 17877 I ChatStatPerf: rootcp.trim files=13 total_kb=2942
12-09 17:42:11.033 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103028 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=0 total_ms=28
12-09 17:42:11.056 17649 17883 I ChatStatPerf: rootcp.trim files=14 total_kb=3098
12-09 17:42:11.057 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=159190 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=0 total_ms=24
12-09 17:42:11.082 17649 17885 I ChatStatPerf: rootcp.trim files=15 total_kb=3275
12-09 17:42:11.082 17649 17885 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=181511 inflight=2 cp1_ms=33 cp_ms=33 trim_ms=0 total_ms=34
12-09 17:42:11.134 17649 17883 I ChatStatPerf: rootcp.trim files=16 total_kb=3304
12-09 17:42:11.134 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=29767 inflight=1 cp1_ms=24 cp_ms=24 trim_ms=7 total_ms=32
12-09 17:42:11.152 17649 17877 I ChatStatPerf: rootcp.trim files=17 total_kb=5481
12-09 17:42:11.152 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=2229014 inflight=2 cp1_ms=26 cp_ms=26 trim_ms=0 total_ms=28
12-09 17:42:11.185 17649 17872 I ChatStatPerf: rootcp.trim files=18 total_kb=5678
12-09 17:42:11.185 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=201622 inflight=2 cp1_ms=37 cp_ms=38 trim_ms=0 total_ms=39
12-09 17:42:11.318 17649 17872 I ChatStatPerf: rootcp.trim files=19 total_kb=5815
12-09 17:42:11.318 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=140628 inflight=1 cp1_ms=26 cp_ms=26 trim_ms=14 total_ms=42
12-09 17:42:11.335 17649 17877 I ChatStatPerf: rootcp.trim files=20 total_kb=5996
12-09 17:42:11.335 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185518 inflight=2 cp1_ms=35 cp_ms=35 trim_ms=0 total_ms=36
12-09 17:42:11.369 17649 17883 I ChatStatPerf: rootcp.trim files=21 total_kb=6193
12-09 17:42:11.369 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=200899 inflight=2 cp1_ms=53 cp_ms=53 trim_ms=0 total_ms=54
12-09 17:42:15.370 17950 17950 I ChatStatPerf: measurement S1 run=1 event=scroll2
12-09 17:42:15.752 17649 17883 I ChatStatPerf: rootcp.trim files=22 total_kb=6361
12-09 17:42:15.752 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=172989 inflight=1 cp1_ms=37 cp_ms=37 trim_ms=9 total_ms=47
12-09 17:42:15.776 17649 17877 I ChatStatPerf: rootcp.trim files=23 total_kb=6676
12-09 17:42:15.776 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=321866 inflight=2 cp1_ms=48 cp_ms=48 trim_ms=2 total_ms=50
12-09 17:42:15.802 17649 17872 I ChatStatPerf: rootcp.trim files=24 total_kb=6826
12-09 17:42:15.802 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=154263 inflight=2 cp1_ms=51 cp_ms=51 trim_ms=0 total_ms=53
12-09 17:42:15.881 17649 17883 I ChatStatPerf: rootcp.trim files=25 total_kb=7107
12-09 17:42:15.881 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=287527 inflight=1 cp1_ms=32 cp_ms=32 trim_ms=24 total_ms=56
12-09 17:42:15.892 17649 17872 I ChatStatPerf: rootcp.trim files=26 total_kb=7297
12-09 17:42:15.892 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=194488 inflight=1 cp1_ms=31 cp_ms=31 trim_ms=3 total_ms=36
12-09 17:42:15.918 17649 17885 I ChatStatPerf: rootcp.trim files=27 total_kb=7431
12-09 17:42:15.919 17649 17885 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136751 inflight=2 cp1_ms=35 cp_ms=35 trim_ms=2 total_ms=39
12-09 17:42:16.017 17649 17872 I ChatStatPerf: rootcp.trim files=28 total_kb=7527
12-09 17:42:16.017 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=99116 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=13 total_ms=42
12-09 17:42:16.045 17649 17877 I ChatStatPerf: rootcp.trim files=29 total_kb=7629
12-09 17:42:16.045 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103533 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=0 total_ms=29
12-09 17:42:16.077 17649 17883 I ChatStatPerf: rootcp.trim files=30 total_kb=7742
12-09 17:42:16.077 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=115661 inflight=2 cp1_ms=60 cp_ms=60 trim_ms=0 total_ms=72
12-09 17:42:16.110 17649 17872 I ChatStatPerf: rootcp.trim files=31 total_kb=7872
12-09 17:42:16.111 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=133463 inflight=2 cp1_ms=36 cp_ms=37 trim_ms=2 total_ms=40
12-09 17:42:16.152 17649 17883 I ChatStatPerf: rootcp.trim files=32 total_kb=8025
12-09 17:42:16.152 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=157299 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=0 total_ms=29
12-09 17:42:16.183 17649 17877 I ChatStatPerf: rootcp.trim files=33 total_kb=8147
12-09 17:42:16.183 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=124951 inflight=2 cp1_ms=35 cp_ms=35 trim_ms=2 total_ms=38
12-09 17:42:16.277 17649 17877 I ChatStatPerf: rootcp.trim files=34 total_kb=8305
12-09 17:42:16.277 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=160771 inflight=1 cp1_ms=32 cp_ms=32 trim_ms=1 total_ms=34
12-09 17:42:16.396 17649 17877 I ChatStatPerf: rootcp.trim files=35 total_kb=8485
12-09 17:42:16.396 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185197 inflight=1 cp1_ms=31 cp_ms=31 trim_ms=2 total_ms=34
12-09 17:42:16.425 17649 17883 I ChatStatPerf: rootcp.trim files=36 total_kb=8692
12-09 17:42:16.425 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=211997 inflight=1 cp1_ms=28 cp_ms=29 trim_ms=0 total_ms=30
12-09 17:42:20.064 17976 17976 I ChatStatPerf: measurement S1 run=1 event=scroll3
12-09 17:42:20.507 17649 17883 I ChatStatPerf: rootcp.trim files=37 total_kb=8857
12-09 17:42:20.507 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=168450 inflight=1 cp1_ms=33 cp_ms=33 trim_ms=8 total_ms=42
12-09 17:42:20.526 17649 17877 I ChatStatPerf: rootcp.trim files=38 total_kb=9050
12-09 17:42:20.526 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=197874 inflight=2 cp1_ms=39 cp_ms=39 trim_ms=0 total_ms=40
12-09 17:42:20.560 17649 17872 I ChatStatPerf: rootcp.trim files=39 total_kb=9183
12-09 17:42:20.560 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136516 inflight=2 cp1_ms=50 cp_ms=50 trim_ms=4 total_ms=55
12-09 17:42:20.631 17649 17877 I ChatStatPerf: rootcp.trim files=40 total_kb=9538
12-09 17:42:20.632 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=362564 inflight=1 cp1_ms=33 cp_ms=34 trim_ms=14 total_ms=49
12-09 17:42:20.651 17649 17885 I ChatStatPerf: rootcp.trim files=41 total_kb=9819
12-09 17:42:20.651 17649 17885 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=288177 inflight=2 cp1_ms=46 cp_ms=46 trim_ms=1 total_ms=48
12-09 17:42:20.680 17649 17883 I ChatStatPerf: rootcp.trim files=42 total_kb=9928
12-09 17:42:20.680 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=111518 inflight=2 cp1_ms=48 cp_ms=48 trim_ms=1 total_ms=51
12-09 17:42:20.772 17649 17885 I ChatStatPerf: rootcp.trim files=43 total_kb=10932
12-09 17:42:20.773 17649 17885 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=1028063 inflight=1 cp1_ms=37 cp_ms=37 trim_ms=0 total_ms=51
12-09 17:42:20.812 17649 17877 I ChatStatPerf: rootcp.trim files=44 total_kb=11195
12-09 17:42:20.813 17649 17877 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=269258 inflight=2 cp1_ms=48 cp_ms=48 trim_ms=11 total_ms=59
12-09 17:42:20.835 17649 17883 I ChatStatPerf: rootcp.trim files=45 total_kb=11245
12-09 17:42:20.836 17649 17883 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=51941 inflight=3 cp1_ms=77 cp_ms=77 trim_ms=4 total_ms=101
12-09 17:42:20.859 17649 17872 I ChatStatPerf: rootcp.trim files=46 total_kb=11371
12-09 17:42:20.860 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=128568 inflight=2 cp1_ms=46 cp_ms=46 trim_ms=0 total_ms=47
12-09 17:42:21.045 17649 17885 I ChatStatPerf: rootcp.trim files=47 total_kb=11628
12-09 17:42:21.045 17649 17885 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=262932 inflight=1 cp1_ms=29 cp_ms=29 trim_ms=1 total_ms=31
12-09 17:42:21.086 17649 17872 I ChatStatPerf: rootcp.trim files=48 total_kb=11726
12-09 17:42:21.086 17649 17872 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100459 inflight=2 cp1_ms=48 cp_ms=48 trim_ms=0 total_ms=49
```

### S1_run2

```text
--------- beginning of main
12-09 17:43:00.052 18350 18350 I ChatStatPerf: measurement S1 run=2 event=sheet_tap
12-09 17:43:01.279 18152 18220 I ChatStatPerf: rootcp.trim files=3 total_kb=829
12-09 17:43:01.279 18152 18220 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=260913 inflight=1 cp1_ms=39 cp_ms=39 trim_ms=55 total_ms=95
12-09 17:43:01.283 18152 18221 I ChatStatPerf: rootcp.trim files=3 total_kb=829
12-09 17:43:01.283 18152 18221 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=315843 inflight=2 cp1_ms=36 cp_ms=36 trim_ms=36 total_ms=73
12-09 17:43:01.284 18152 18225 I ChatStatPerf: rootcp.trim files=3 total_kb=829
12-09 17:43:01.285 18152 18225 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=272755 inflight=3 cp1_ms=48 cp_ms=48 trim_ms=13 total_ms=118
12-09 17:43:01.313 18152 18223 I ChatStatPerf: rootcp.trim files=4 total_kb=1136
12-09 17:43:01.313 18152 18223 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=314405 inflight=3 cp1_ms=65 cp_ms=65 trim_ms=14 total_ms=166
12-09 17:43:01.343 18152 18224 I ChatStatPerf: rootcp.trim files=6 total_kb=1513
12-09 17:43:01.343 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=195616 inflight=3 cp1_ms=70 cp_ms=70 trim_ms=14 total_ms=86
12-09 17:43:01.373 18152 18361 I ChatStatPerf: rootcp.trim files=6 total_kb=1513
12-09 17:43:01.373 18152 18361 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=189923 inflight=4 cp1_ms=88 cp_ms=88 trim_ms=25 total_ms=151
12-09 17:43:01.416 18152 18219 I ChatStatPerf: rootcp.trim files=7 total_kb=1805
12-09 17:43:01.418 18152 18219 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=299276 inflight=5 cp1_ms=129 cp_ms=129 trim_ms=28 total_ms=185
12-09 17:43:01.423 18152 18249 I ChatStatPerf: rootcp.trim files=8 total_kb=1940
12-09 17:43:01.424 18152 18249 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=137980 inflight=5 cp1_ms=142 cp_ms=142 trim_ms=2 total_ms=145
12-09 17:43:01.435 18152 18362 I ChatStatPerf: rootcp.trim files=9 total_kb=2038
12-09 17:43:01.435 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100460 inflight=5 cp1_ms=122 cp_ms=122 trim_ms=0 total_ms=123
12-09 17:43:01.475 18152 18372 I ChatStatPerf: rootcp.trim files=10 total_kb=2613
12-09 17:43:01.475 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=589502 inflight=4 cp1_ms=101 cp_ms=101 trim_ms=0 total_ms=102
12-09 17:43:01.512 18152 18224 I ChatStatPerf: rootcp.trim files=11 total_kb=2671
12-09 17:43:01.512 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=58633 inflight=4 cp1_ms=96 cp_ms=96 trim_ms=0 total_ms=116
12-09 17:43:01.540 18152 18363 I ChatStatPerf: rootcp.trim files=12 total_kb=2842
12-09 17:43:01.540 18152 18363 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=175159 inflight=5 cp1_ms=124 cp_ms=124 trim_ms=0 total_ms=125
12-09 17:43:15.350 18391 18391 I ChatStatPerf: measurement S1 run=2 event=scroll1
12-09 17:43:15.652 18152 18372 I ChatStatPerf: rootcp.trim files=13 total_kb=2942
12-09 17:43:15.652 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103028 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=1 total_ms=29
12-09 17:43:15.701 18152 18363 I ChatStatPerf: rootcp.trim files=14 total_kb=3120
12-09 17:43:15.701 18152 18363 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=181511 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=0 total_ms=28
12-09 17:43:15.734 18152 18224 I ChatStatPerf: rootcp.trim files=15 total_kb=3275
12-09 17:43:15.734 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=159190 inflight=2 cp1_ms=38 cp_ms=38 trim_ms=2 total_ms=41
12-09 17:43:15.821 18152 18224 I ChatStatPerf: rootcp.trim files=16 total_kb=3304
12-09 17:43:15.821 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=29767 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=4 total_ms=30
12-09 17:43:15.848 18152 18372 I ChatStatPerf: rootcp.trim files=17 total_kb=3501
12-09 17:43:15.848 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=201622 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=0 total_ms=28
12-09 17:43:15.876 18152 18363 I ChatStatPerf: rootcp.trim files=18 total_kb=5678
12-09 17:43:15.876 18152 18363 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=2229014 inflight=2 cp1_ms=54 cp_ms=54 trim_ms=0 total_ms=70
12-09 17:43:16.008 18152 18224 I ChatStatPerf: rootcp.trim files=19 total_kb=5859
12-09 17:43:16.008 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185518 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=0 total_ms=53
12-09 17:43:16.035 18152 18372 I ChatStatPerf: rootcp.trim files=20 total_kb=6055
12-09 17:43:16.036 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=200899 inflight=2 cp1_ms=49 cp_ms=49 trim_ms=3 total_ms=72
12-09 17:43:16.059 18152 18362 I ChatStatPerf: rootcp.trim files=21 total_kb=6193
12-09 17:43:16.059 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=140628 inflight=3 cp1_ms=75 cp_ms=75 trim_ms=0 total_ms=77
12-09 17:43:20.126 18415 18415 I ChatStatPerf: measurement S1 run=2 event=scroll2
12-09 17:43:20.492 18152 18362 I ChatStatPerf: rootcp.trim files=22 total_kb=6361
12-09 17:43:20.493 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=172989 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=11 total_ms=41
12-09 17:43:20.511 18152 18372 I ChatStatPerf: rootcp.trim files=23 total_kb=6676
12-09 17:43:20.511 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=321866 inflight=2 cp1_ms=38 cp_ms=38 trim_ms=3 total_ms=43
12-09 17:43:20.531 18152 18224 I ChatStatPerf: rootcp.trim files=24 total_kb=6826
12-09 17:43:20.532 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=154263 inflight=2 cp1_ms=37 cp_ms=38 trim_ms=0 total_ms=39
12-09 17:43:20.621 18152 18372 I ChatStatPerf: rootcp.trim files=25 total_kb=7016
12-09 17:43:20.621 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=194488 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=1 total_ms=35
12-09 17:43:20.654 18152 18362 I ChatStatPerf: rootcp.trim files=26 total_kb=7297
12-09 17:43:20.655 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=287527 inflight=2 cp1_ms=38 cp_ms=39 trim_ms=3 total_ms=43
12-09 17:43:20.670 18152 18224 I ChatStatPerf: rootcp.trim files=27 total_kb=7431
12-09 17:43:20.671 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136751 inflight=3 cp1_ms=51 cp_ms=51 trim_ms=0 total_ms=52
12-09 17:43:20.732 18152 18372 I ChatStatPerf: rootcp.trim files=28 total_kb=7527
12-09 17:43:20.732 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=99116 inflight=1 cp1_ms=24 cp_ms=24 trim_ms=16 total_ms=41
12-09 17:43:20.743 18152 18363 I ChatStatPerf: rootcp.trim files=29 total_kb=7640
12-09 17:43:20.743 18152 18363 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=115661 inflight=2 cp1_ms=28 cp_ms=28 trim_ms=0 total_ms=30
12-09 17:43:20.770 18152 18223 I ChatStatPerf: rootcp.trim files=30 total_kb=7742
12-09 17:43:20.771 18152 18223 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103533 inflight=2 cp1_ms=38 cp_ms=38 trim_ms=1 total_ms=39
12-09 17:43:24.851 18436 18436 I ChatStatPerf: measurement S1 run=2 event=scroll3
12-09 17:43:25.208 18152 18223 I ChatStatPerf: rootcp.trim files=31 total_kb=7864
12-09 17:43:25.209 18152 18223 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=124951 inflight=1 cp1_ms=29 cp_ms=29 trim_ms=5 total_ms=43
12-09 17:43:25.233 18152 18363 I ChatStatPerf: rootcp.trim files=32 total_kb=7994
12-09 17:43:25.233 18152 18363 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=133463 inflight=2 cp1_ms=32 cp_ms=33 trim_ms=4 total_ms=37
12-09 17:43:25.254 18152 18372 I ChatStatPerf: rootcp.trim files=33 total_kb=8147
12-09 17:43:25.254 18152 18372 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=157299 inflight=2 cp1_ms=45 cp_ms=45 trim_ms=0 total_ms=47
12-09 17:43:25.326 18152 18223 I ChatStatPerf: rootcp.trim files=34 total_kb=8355
12-09 17:43:25.326 18152 18223 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=211997 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=0 total_ms=38
12-09 17:43:25.351 18152 18224 I ChatStatPerf: rootcp.trim files=35 total_kb=8535
12-09 17:43:25.351 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185197 inflight=2 cp1_ms=30 cp_ms=30 trim_ms=0 total_ms=47
12-09 17:43:25.381 18152 18362 I ChatStatPerf: rootcp.trim files=36 total_kb=8692
12-09 17:43:25.381 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=160771 inflight=3 cp1_ms=59 cp_ms=59 trim_ms=1 total_ms=62
12-09 17:43:25.440 18152 18223 I ChatStatPerf: rootcp.trim files=37 total_kb=8857
12-09 17:43:25.440 18152 18223 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=168450 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=11 total_ms=37
12-09 17:43:25.452 18152 18224 I ChatStatPerf: rootcp.trim files=38 total_kb=9050
12-09 17:43:25.452 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=197874 inflight=2 cp1_ms=33 cp_ms=34 trim_ms=1 total_ms=35
12-09 17:43:25.476 18152 18362 I ChatStatPerf: rootcp.trim files=39 total_kb=9183
12-09 17:43:25.476 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136516 inflight=2 cp1_ms=34 cp_ms=34 trim_ms=2 total_ms=37
12-09 17:43:25.698 18152 18362 I ChatStatPerf: rootcp.trim files=40 total_kb=9465
12-09 17:43:25.698 18152 18362 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=288177 inflight=1 cp1_ms=26 cp_ms=26 trim_ms=5 total_ms=32
12-09 17:43:25.736 18152 18224 I ChatStatPerf: rootcp.trim files=41 total_kb=9574
12-09 17:43:25.737 18152 18224 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=111518 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=5 total_ms=29
12-09 17:43:25.762 18152 18223 I ChatStatPerf: rootcp.trim files=42 total_kb=9928
12-09 17:43:25.762 18152 18223 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=362564 inflight=1 cp1_ms=24 cp_ms=24 trim_ms=1 total_ms=26
```

### S1_run3

```text
--------- beginning of main
12-09 17:43:59.981 19094 19094 I ChatStatPerf: measurement S1 run=3 event=sheet_tap
12-09 17:44:01.169 18695 18891 I ChatStatPerf: rootcp.trim files=3 total_kb=693
12-09 17:44:01.169 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=272755 inflight=1 cp1_ms=24 cp_ms=24 trim_ms=21 total_ms=46
12-09 17:44:01.181 18695 18821 I ChatStatPerf: rootcp.trim files=3 total_kb=693
12-09 17:44:01.181 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=299276 inflight=1 cp1_ms=19 cp_ms=19 trim_ms=68 total_ms=88
12-09 17:44:01.220 18695 18823 I ChatStatPerf: rootcp.trim files=4 total_kb=878
12-09 17:44:01.221 18695 18823 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=137980 inflight=2 cp1_ms=28 cp_ms=28 trim_ms=47 total_ms=75
12-09 17:44:01.222 18695 19112 I ChatStatPerf: rootcp.trim files=4 total_kb=878
12-09 17:44:01.223 18695 19112 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=189923 inflight=2 cp1_ms=44 cp_ms=44 trim_ms=19 total_ms=65
12-09 17:44:01.252 18695 18818 I ChatStatPerf: rootcp.trim files=6 total_kb=1494
12-09 17:44:01.253 18695 18818 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=314405 inflight=3 cp1_ms=69 cp_ms=69 trim_ms=2 total_ms=180
12-09 17:44:01.266 18695 19110 I ChatStatPerf: rootcp.trim files=6 total_kb=1494
12-09 17:44:01.266 18695 19110 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=315843 inflight=3 cp1_ms=57 cp_ms=58 trim_ms=39 total_ms=97
12-09 17:44:01.303 18695 18816 I ChatStatPerf: rootcp.trim files=7 total_kb=1749
12-09 17:44:01.303 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=260913 inflight=4 cp1_ms=84 cp_ms=84 trim_ms=22 total_ms=107
12-09 17:44:01.307 18695 18817 I ChatStatPerf: rootcp.trim files=8 total_kb=1940
12-09 17:44:01.308 18695 18817 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=195616 inflight=3 cp1_ms=73 cp_ms=73 trim_ms=0 total_ms=74
12-09 17:44:01.346 18695 19109 I ChatStatPerf: rootcp.trim files=9 total_kb=2038
12-09 17:44:01.346 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100460 inflight=4 cp1_ms=103 cp_ms=104 trim_ms=0 total_ms=104
12-09 17:44:01.365 18695 18821 I ChatStatPerf: rootcp.trim files=10 total_kb=2613
12-09 17:44:01.365 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=589502 inflight=4 cp1_ms=98 cp_ms=98 trim_ms=0 total_ms=99
12-09 17:44:01.406 18695 19111 I ChatStatPerf: rootcp.trim files=11 total_kb=2671
12-09 17:44:01.406 18695 19111 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=58633 inflight=4 cp1_ms=102 cp_ms=102 trim_ms=0 total_ms=103
12-09 17:44:01.438 18695 18891 I ChatStatPerf: rootcp.trim files=12 total_kb=2842
12-09 17:44:01.438 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=175159 inflight=5 cp1_ms=134 cp_ms=134 trim_ms=0 total_ms=158
12-09 17:44:15.224 19146 19146 I ChatStatPerf: measurement S1 run=3 event=scroll1
12-09 17:44:15.535 18695 18821 I ChatStatPerf: rootcp.trim files=14 total_kb=3120
12-09 17:44:15.536 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103028 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=32 total_ms=61
12-09 17:44:15.539 18695 18891 I ChatStatPerf: rootcp.trim files=14 total_kb=3120
12-09 17:44:15.539 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=181511 inflight=1 cp1_ms=19 cp_ms=19 trim_ms=9 total_ms=28
12-09 17:44:15.569 18695 19111 I ChatStatPerf: rootcp.trim files=15 total_kb=3275
12-09 17:44:15.569 18695 19111 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=159190 inflight=1 cp1_ms=33 cp_ms=34 trim_ms=0 total_ms=34
12-09 17:44:15.677 18695 18821 I ChatStatPerf: rootcp.trim files=16 total_kb=3304
12-09 17:44:15.678 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=29767 inflight=1 cp1_ms=30 cp_ms=30 trim_ms=5 total_ms=37
12-09 17:44:15.699 18695 18891 I ChatStatPerf: rootcp.trim files=17 total_kb=5481
12-09 17:44:15.699 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=2229014 inflight=2 cp1_ms=39 cp_ms=40 trim_ms=0 total_ms=41
12-09 17:44:15.722 18695 19111 I ChatStatPerf: rootcp.trim files=18 total_kb=5678
12-09 17:44:15.722 18695 19111 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=201622 inflight=2 cp1_ms=46 cp_ms=46 trim_ms=0 total_ms=47
12-09 17:44:15.791 18695 18821 I ChatStatPerf: rootcp.trim files=19 total_kb=5874
12-09 17:44:15.791 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=200899 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=12 total_ms=36
12-09 17:44:15.814 18695 18816 I ChatStatPerf: rootcp.trim files=20 total_kb=6055
12-09 17:44:15.814 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185518 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=0 total_ms=27
12-09 17:44:15.839 18695 19109 I ChatStatPerf: rootcp.trim files=21 total_kb=6193
12-09 17:44:15.839 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=140628 inflight=2 cp1_ms=25 cp_ms=25 trim_ms=0 total_ms=27
12-09 17:44:15.955 18695 19109 I ChatStatPerf: rootcp.trim files=22 total_kb=6343
12-09 17:44:15.955 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=154263 inflight=1 cp1_ms=26 cp_ms=26 trim_ms=5 total_ms=33
12-09 17:44:15.979 18695 18816 I ChatStatPerf: rootcp.trim files=23 total_kb=6657
12-09 17:44:15.979 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=321866 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=0 total_ms=26
12-09 17:44:16.035 18695 19109 I ChatStatPerf: rootcp.trim files=24 total_kb=6826
12-09 17:44:16.035 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=172989 inflight=1 cp1_ms=24 cp_ms=24 trim_ms=0 total_ms=25
12-09 17:44:19.946 19175 19175 I ChatStatPerf: measurement S1 run=3 event=scroll2
12-09 17:44:20.320 18695 19109 I ChatStatPerf: rootcp.trim files=25 total_kb=7016
12-09 17:44:20.320 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=194488 inflight=1 cp1_ms=36 cp_ms=36 trim_ms=0 total_ms=37
12-09 17:44:20.412 18695 18816 I ChatStatPerf: rootcp.trim files=26 total_kb=7297
12-09 17:44:20.412 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=287527 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=0 total_ms=24
12-09 17:44:20.437 18695 19109 I ChatStatPerf: rootcp.trim files=27 total_kb=7431
12-09 17:44:20.437 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136751 inflight=2 cp1_ms=48 cp_ms=48 trim_ms=0 total_ms=59
12-09 17:44:20.523 18695 18816 I ChatStatPerf: rootcp.trim files=28 total_kb=7527
12-09 17:44:20.523 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=99116 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=12 total_ms=38
12-09 17:44:20.535 18695 19109 I ChatStatPerf: rootcp.trim files=29 total_kb=7640
12-09 17:44:20.535 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=115661 inflight=2 cp1_ms=31 cp_ms=31 trim_ms=0 total_ms=32
12-09 17:44:20.559 18695 18821 I ChatStatPerf: rootcp.trim files=30 total_kb=7742
12-09 17:44:20.559 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103533 inflight=2 cp1_ms=37 cp_ms=37 trim_ms=0 total_ms=38
12-09 17:44:20.714 18695 18821 I ChatStatPerf: rootcp.trim files=31 total_kb=7864
12-09 17:44:20.715 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=124951 inflight=1 cp1_ms=25 cp_ms=26 trim_ms=12 total_ms=38
12-09 17:44:20.742 18695 18816 I ChatStatPerf: rootcp.trim files=32 total_kb=7994
12-09 17:44:20.743 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=133463 inflight=1 cp1_ms=26 cp_ms=26 trim_ms=3 total_ms=30
12-09 17:44:20.770 18695 19109 I ChatStatPerf: rootcp.trim files=33 total_kb=8147
12-09 17:44:20.771 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=157299 inflight=2 cp1_ms=54 cp_ms=54 trim_ms=2 total_ms=72
12-09 17:44:24.625 19200 19200 I ChatStatPerf: measurement S1 run=3 event=scroll3
12-09 17:44:24.879 18695 19109 I ChatStatPerf: rootcp.trim files=34 total_kb=8355
12-09 17:44:24.879 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=211997 inflight=1 cp1_ms=30 cp_ms=30 trim_ms=8 total_ms=39
12-09 17:44:24.895 18695 18816 I ChatStatPerf: rootcp.trim files=35 total_kb=8535
12-09 17:44:24.895 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185197 inflight=2 cp1_ms=34 cp_ms=34 trim_ms=1 total_ms=35
12-09 17:44:24.919 18695 18821 I ChatStatPerf: rootcp.trim files=36 total_kb=8692
12-09 17:44:24.919 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=160771 inflight=2 cp1_ms=40 cp_ms=40 trim_ms=0 total_ms=41
12-09 17:44:25.011 18695 18821 I ChatStatPerf: rootcp.trim files=37 total_kb=8857
12-09 17:44:25.011 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=168450 inflight=1 cp1_ms=30 cp_ms=30 trim_ms=14 total_ms=45
12-09 17:44:25.025 18695 19109 I ChatStatPerf: rootcp.trim files=38 total_kb=9050
12-09 17:44:25.025 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=197874 inflight=2 cp1_ms=39 cp_ms=39 trim_ms=0 total_ms=40
12-09 17:44:25.055 18695 18816 I ChatStatPerf: rootcp.trim files=39 total_kb=9183
12-09 17:44:25.055 18695 18816 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136516 inflight=2 cp1_ms=41 cp_ms=42 trim_ms=3 total_ms=45
12-09 17:44:25.118 18695 18821 I ChatStatPerf: rootcp.trim files=40 total_kb=9465
12-09 17:44:25.118 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=288177 inflight=1 cp1_ms=26 cp_ms=26 trim_ms=6 total_ms=33
12-09 17:44:25.150 18695 19109 I ChatStatPerf: rootcp.trim files=41 total_kb=9819
12-09 17:44:25.151 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=362564 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=4 total_ms=44
12-09 17:44:25.171 18695 18891 I ChatStatPerf: rootcp.trim files=42 total_kb=9928
12-09 17:44:25.171 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=111518 inflight=2 cp1_ms=32 cp_ms=32 trim_ms=0 total_ms=33
12-09 17:44:25.258 18695 18891 I ChatStatPerf: rootcp.trim files=43 total_kb=10932
12-09 17:44:25.258 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=1028063 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=13 total_ms=42
12-09 17:44:25.267 18695 19109 I ChatStatPerf: rootcp.trim files=44 total_kb=10983
12-09 17:44:25.268 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=51941 inflight=2 cp1_ms=32 cp_ms=33 trim_ms=0 total_ms=34
12-09 17:44:25.297 18695 18821 I ChatStatPerf: rootcp.trim files=45 total_kb=11245
12-09 17:44:25.298 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=269258 inflight=2 cp1_ms=37 cp_ms=37 trim_ms=3 total_ms=41
12-09 17:44:25.520 18695 18891 I ChatStatPerf: rootcp.trim files=46 total_kb=11371
12-09 17:44:25.520 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=128568 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=12 total_ms=40
12-09 17:44:25.535 18695 18821 I ChatStatPerf: rootcp.trim files=47 total_kb=11469
12-09 17:44:25.535 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100459 inflight=2 cp1_ms=35 cp_ms=35 trim_ms=0 total_ms=37
12-09 17:44:25.573 18695 19109 I ChatStatPerf: rootcp.trim files=48 total_kb=11726
12-09 17:44:25.573 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=262932 inflight=2 cp1_ms=45 cp_ms=45 trim_ms=7 total_ms=53
12-09 17:44:25.630 18695 18821 I ChatStatPerf: rootcp.trim files=49 total_kb=11901
12-09 17:44:25.630 18695 18821 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=178959 inflight=1 cp1_ms=34 cp_ms=34 trim_ms=0 total_ms=36
12-09 17:44:25.666 18695 18891 I ChatStatPerf: rootcp.trim files=50 total_kb=12143
12-09 17:44:25.666 18695 18891 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=248626 inflight=2 cp1_ms=46 cp_ms=46 trim_ms=0 total_ms=47
12-09 17:44:25.702 18695 19109 I ChatStatPerf: rootcp.trim files=51 total_kb=12211
12-09 17:44:25.702 18695 19109 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=68654 inflight=2 cp1_ms=51 cp_ms=51 trim_ms=0 total_ms=52
```

### S2_run1

```text
--------- beginning of main
12-09 17:45:08.269 19930 19930 I ChatStatPerf: measurement S2 run=1 event=sheet_tap
12-09 17:45:09.459 19349 19500 I ChatStatPerf: rootcp.hit kind=image us=244
12-09 17:45:09.487 19349 19499 I ChatStatPerf: rootcp.hit kind=image us=633
12-09 17:45:09.501 19349 19498 I ChatStatPerf: rootcp.hit kind=image us=55770
12-09 17:45:09.521 19349 19526 I ChatStatPerf: rootcp.hit kind=image us=254
12-09 17:45:09.553 19349 19939 I ChatStatPerf: rootcp.hit kind=image us=559
12-09 17:45:09.553 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=50936
12-09 17:45:09.557 19349 19503 I ChatStatPerf: rootcp.hit kind=image us=15844
12-09 17:45:09.599 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=300
12-09 17:45:09.599 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=10783
12-09 17:45:09.666 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=537
12-09 17:45:09.693 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=204
12-09 17:45:09.705 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=226
12-09 17:45:23.606 19962 19962 I ChatStatPerf: measurement S2 run=1 event=scroll1
12-09 17:45:23.959 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=306
12-09 17:45:23.985 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=339
12-09 17:45:23.985 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=44927
12-09 17:45:24.035 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=431
12-09 17:45:24.051 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=231
12-09 17:45:24.066 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=236
12-09 17:45:24.169 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=9547
12-09 17:45:24.202 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=184
12-09 17:45:24.202 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=8035
12-09 17:45:24.303 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=265
12-09 17:45:28.326 19978 19978 I ChatStatPerf: measurement S2 run=1 event=scroll2
12-09 17:45:28.636 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=247
12-09 17:45:28.653 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=593
12-09 17:45:28.778 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=413
12-09 17:45:28.816 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=390
12-09 17:45:28.817 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=19407
12-09 17:45:28.923 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=219
12-09 17:45:28.963 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=272
12-09 17:45:28.965 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=18414
12-09 17:45:32.996 19989 19989 I ChatStatPerf: measurement S2 run=1 event=scroll3
12-09 17:45:33.332 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=384
12-09 17:45:33.355 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=328
12-09 17:45:33.375 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=220
12-09 17:45:33.452 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=757
12-09 17:45:33.481 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=11510
12-09 17:45:33.488 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=270
12-09 17:45:33.570 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=290
12-09 17:45:33.590 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=242
12-09 17:45:33.611 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=566
12-09 17:45:33.778 19349 19942 I ChatStatPerf: rootcp.hit kind=image us=285
12-09 17:45:33.797 19349 19938 I ChatStatPerf: rootcp.hit kind=image us=630
12-09 17:45:33.814 19349 19501 I ChatStatPerf: rootcp.hit kind=image us=209
```

### S2_run2

```text
--------- beginning of main
12-09 17:46:07.670 20517 20517 I ChatStatPerf: measurement S2 run=2 event=sheet_tap
12-09 17:46:08.776 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=278
12-09 17:46:08.777 20139 20207 I ChatStatPerf: rootcp.hit kind=image us=15913
12-09 17:46:08.802 20139 20208 I ChatStatPerf: rootcp.hit kind=image us=641
12-09 17:46:08.835 20139 20209 I ChatStatPerf: rootcp.hit kind=image us=241
12-09 17:46:08.857 20139 20525 I ChatStatPerf: rootcp.hit kind=image us=259
12-09 17:46:08.860 20139 20524 I ChatStatPerf: rootcp.hit kind=image us=39486
12-09 17:46:08.883 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=257
12-09 17:46:08.905 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=264
12-09 17:46:08.942 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=682
12-09 17:46:09.034 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=619
12-09 17:46:09.051 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=368
12-09 17:46:09.077 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=292
12-09 17:46:22.949 20556 20556 I ChatStatPerf: measurement S2 run=2 event=scroll1
12-09 17:46:23.209 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=232
12-09 17:46:23.236 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=5175
12-09 17:46:23.253 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=224
12-09 17:46:23.357 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=275
12-09 17:46:23.379 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=235
12-09 17:46:23.402 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=415
12-09 17:46:23.460 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=221
12-09 17:46:23.512 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=451
12-09 17:46:23.531 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=497
12-09 17:46:23.628 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=332
12-09 17:46:27.670 20571 20571 I ChatStatPerf: measurement S2 run=2 event=scroll2
12-09 17:46:27.978 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=837
12-09 17:46:28.001 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=211
12-09 17:46:28.116 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=238
12-09 17:46:28.131 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=30750
12-09 17:46:28.147 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=630
12-09 17:46:28.227 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=331
12-09 17:46:28.269 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=15107
12-09 17:46:28.269 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=283
12-09 17:46:28.356 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=284
12-09 17:46:28.409 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=524
12-09 17:46:28.429 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=242
12-09 17:46:32.366 20582 20582 I ChatStatPerf: measurement S2 run=2 event=scroll3
12-09 17:46:32.612 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=346
12-09 17:46:32.647 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=12059
12-09 17:46:32.658 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=330
12-09 17:46:32.719 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=276
12-09 17:46:32.742 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=230
12-09 17:46:32.765 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=225
12-09 17:46:32.849 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=258
12-09 17:46:32.873 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=234
12-09 17:46:32.900 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=470
12-09 17:46:32.952 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=220
12-09 17:46:32.989 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=580
12-09 17:46:33.018 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=522
12-09 17:46:33.121 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=275
12-09 17:46:33.201 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=351
12-09 17:46:33.236 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=247
12-09 17:46:39.016 20139 20526 I ChatStatPerf: rootcp.hit kind=image us=339
12-09 17:46:39.049 20139 20211 I ChatStatPerf: rootcp.hit kind=image us=503
12-09 17:46:39.086 20139 20210 I ChatStatPerf: rootcp.hit kind=image us=273
```

### S2_run3

```text
--------- beginning of main
12-09 17:47:06.674 21087 21087 I ChatStatPerf: measurement S2 run=3 event=sheet_tap
12-09 17:47:07.745 20701 20771 I ChatStatPerf: rootcp.hit kind=image us=24525
12-09 17:47:07.779 20701 20770 I ChatStatPerf: rootcp.hit kind=image us=299
12-09 17:47:07.804 20701 20767 I ChatStatPerf: rootcp.hit kind=image us=34215
12-09 17:47:07.845 20701 21095 I ChatStatPerf: rootcp.hit kind=image us=224
12-09 17:47:07.845 20701 20766 I ChatStatPerf: rootcp.hit kind=image us=14057
12-09 17:47:07.846 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=42139
12-09 17:47:07.867 20701 21094 I ChatStatPerf: rootcp.hit kind=image us=466
12-09 17:47:07.868 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=44371
12-09 17:47:07.905 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=732
12-09 17:47:07.937 20701 21095 I ChatStatPerf: rootcp.hit kind=image us=736
12-09 17:47:07.965 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=236
12-09 17:47:07.998 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=1068
12-09 17:47:21.925 21109 21109 I ChatStatPerf: measurement S2 run=3 event=scroll1
12-09 17:47:22.157 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=258
12-09 17:47:22.193 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=292
12-09 17:47:22.214 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=212
12-09 17:47:22.322 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=279
12-09 17:47:22.341 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=469
12-09 17:47:22.359 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=240
12-09 17:47:22.467 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=580
12-09 17:47:22.467 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=15763
12-09 17:47:22.492 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=226
12-09 17:47:26.629 21121 21121 I ChatStatPerf: measurement S2 run=3 event=scroll2
12-09 17:47:26.887 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=885
12-09 17:47:26.905 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=327
12-09 17:47:26.928 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=516
12-09 17:47:27.030 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=282
12-09 17:47:27.058 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=244
12-09 17:47:27.066 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=17878
12-09 17:47:27.154 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=195
12-09 17:47:27.188 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=229
12-09 17:47:27.203 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=220
12-09 17:47:30.728 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=229
12-09 17:47:31.309 21135 21135 I ChatStatPerf: measurement S2 run=3 event=scroll3
12-09 17:47:31.570 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=302
12-09 17:47:31.602 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=218
12-09 17:47:31.694 20701 20765 I ChatStatPerf: rootcp.hit kind=image us=266
12-09 17:47:31.716 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=362
12-09 17:47:31.742 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=260
12-09 17:47:31.813 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=230
12-09 17:47:31.859 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=16948
12-09 17:47:31.859 20701 21094 I ChatStatPerf: rootcp.hit kind=image us=376
12-09 17:47:32.005 20701 21094 I ChatStatPerf: rootcp.hit kind=image us=195
12-09 17:47:32.018 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=284
12-09 17:47:32.045 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=269
12-09 17:47:32.559 20701 20769 I ChatStatPerf: rootcp.hit kind=image us=377
12-09 17:47:32.609 20701 20768 I ChatStatPerf: rootcp.hit kind=image us=708
```

### S3_run1

```text
--------- beginning of main
12-09 17:49:41.445 24851 24851 I ChatStatPerf: measurement S3 run=1 event=sheet_tap
12-09 17:49:42.764 24396 24494 I ChatStatPerf: rootcp.trim files=2603 total_kb=260790
12-09 17:49:42.829 24396 24494 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=299276 inflight=1 cp1_ms=36 cp_ms=36 trim_ms=192 total_ms=229
12-09 17:49:42.887 24396 24496 I ChatStatPerf: rootcp.trim files=2560 total_kb=257140
12-09 17:49:42.961 24396 24496 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=314405 inflight=2 cp1_ms=65 cp_ms=65 trim_ms=247 total_ms=405
12-09 17:49:43.008 24396 24468 I ChatStatPerf: rootcp.trim files=2552 total_kb=256842
12-09 17:49:43.062 24396 24468 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=195616 inflight=1 cp1_ms=36 cp_ms=36 trim_ms=378 total_ms=415
12-09 17:49:43.131 24396 24465 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.131 24396 24465 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=315843 inflight=3 cp1_ms=90 cp_ms=90 trim_ms=392 total_ms=501
12-09 17:49:43.213 24396 24464 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.222 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=137980 inflight=3 cp1_ms=74 cp_ms=74 trim_ms=460 total_ms=535
12-09 17:49:43.256 24396 24858 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.257 24396 24858 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=189923 inflight=4 cp1_ms=70 cp_ms=70 trim_ms=473 total_ms=580
12-09 17:49:43.298 24396 24495 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.298 24396 24495 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=272755 inflight=4 cp1_ms=75 cp_ms=75 trim_ms=493 total_ms=569
12-09 17:49:43.349 24396 24466 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.350 24396 24466 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=260913 inflight=5 cp1_ms=92 cp_ms=92 trim_ms=519 total_ms=643
12-09 17:49:43.412 24396 24866 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.412 24396 24866 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=175159 inflight=5 cp1_ms=108 cp_ms=109 trim_ms=550 total_ms=659
12-09 17:49:43.445 24396 24860 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.445 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=589502 inflight=5 cp1_ms=111 cp_ms=111 trim_ms=556 total_ms=668
12-09 17:49:43.488 24396 24859 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.488 24396 24859 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100460 inflight=6 cp1_ms=140 cp_ms=140 trim_ms=569 total_ms=729
12-09 17:49:43.547 24396 24861 I ChatStatPerf: rootcp.trim files=2543 total_kb=255942
12-09 17:49:43.547 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=58633 inflight=6 cp1_ms=150 cp_ms=151 trim_ms=600 total_ms=752
12-09 17:49:56.749 24903 24903 I ChatStatPerf: measurement S3 run=1 event=scroll1
12-09 17:49:57.082 24396 24861 I ChatStatPerf: rootcp.trim files=2544 total_kb=256042
12-09 17:49:57.137 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103028 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=96 total_ms=125
12-09 17:49:57.200 24396 24860 I ChatStatPerf: rootcp.trim files=2545 total_kb=256275
12-09 17:49:57.261 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=181511 inflight=1 cp1_ms=29 cp_ms=29 trim_ms=172 total_ms=209
12-09 17:49:57.318 24396 24859 I ChatStatPerf: rootcp.trim files=2545 total_kb=258378
12-09 17:49:57.373 24396 24859 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=159190 inflight=2 cp1_ms=36 cp_ms=37 trim_ms=263 total_ms=300
12-09 17:49:57.405 24396 24866 I ChatStatPerf: rootcp.trim files=2524 total_kb=256493
12-09 17:49:57.458 24396 24866 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=29767 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=263 total_ms=287
12-09 17:49:57.487 24396 24495 I ChatStatPerf: rootcp.trim files=2519 total_kb=255993
12-09 17:49:57.490 24396 24495 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=201622 inflight=2 cp1_ms=24 cp_ms=24 trim_ms=272 total_ms=305
12-09 17:49:57.523 24396 24466 I ChatStatPerf: rootcp.trim files=2520 total_kb=256143
12-09 17:49:57.574 24396 24466 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=2229014 inflight=2 cp1_ms=43 cp_ms=43 trim_ms=329 total_ms=373
12-09 17:49:57.629 24396 24861 I ChatStatPerf: rootcp.trim files=2518 total_kb=255943
12-09 17:49:57.632 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=200899 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=309 total_ms=333
12-09 17:49:57.670 24396 24858 I ChatStatPerf: rootcp.trim files=2518 total_kb=255943
12-09 17:49:57.671 24396 24858 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185518 inflight=1 cp1_ms=21 cp_ms=21 trim_ms=322 total_ms=358
12-09 17:49:57.706 24396 24860 I ChatStatPerf: rootcp.trim files=2518 total_kb=255943
12-09 17:49:57.706 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=140628 inflight=2 cp1_ms=49 cp_ms=49 trim_ms=328 total_ms=379
12-09 17:49:57.774 24396 24859 I ChatStatPerf: rootcp.trim files=2518 total_kb=255943
12-09 17:49:57.774 24396 24859 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=154263 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=299 total_ms=328
12-09 17:50:01.467 24937 24937 I ChatStatPerf: measurement S3 run=1 event=scroll2
12-09 17:50:01.880 24396 24859 I ChatStatPerf: rootcp.trim files=2519 total_kb=256112
12-09 17:50:01.936 24396 24859 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=172989 inflight=1 cp1_ms=32 cp_ms=33 trim_ms=93 total_ms=130
12-09 17:50:02.001 24396 24860 I ChatStatPerf: rootcp.trim files=2518 total_kb=256226
12-09 17:50:02.056 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=321866 inflight=2 cp1_ms=44 cp_ms=45 trim_ms=188 total_ms=233
12-09 17:50:02.125 24396 24861 I ChatStatPerf: rootcp.trim files=2518 total_kb=256531
12-09 17:50:02.177 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136751 inflight=1 cp1_ms=30 cp_ms=31 trim_ms=222 total_ms=254
12-09 17:50:02.229 24396 24858 I ChatStatPerf: rootcp.trim files=2515 total_kb=256242
12-09 17:50:02.283 24396 24858 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=194488 inflight=2 cp1_ms=57 cp_ms=57 trim_ms=302 total_ms=368
12-09 17:50:02.323 24396 24466 I ChatStatPerf: rootcp.trim files=2513 total_kb=256064
12-09 17:50:02.374 24396 24466 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=287527 inflight=3 cp1_ms=56 cp_ms=56 trim_ms=365 total_ms=422
12-09 17:50:02.415 24396 24859 I ChatStatPerf: rootcp.trim files=2514 total_kb=256247
12-09 17:50:02.465 24396 24859 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=99116 inflight=1 cp1_ms=24 cp_ms=24 trim_ms=393 total_ms=418
12-09 17:50:02.498 24396 24495 I ChatStatPerf: rootcp.trim files=2511 total_kb=255947
12-09 17:50:02.499 24396 24495 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=115661 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=398 total_ms=424
12-09 17:50:02.535 24396 24866 I ChatStatPerf: rootcp.trim files=2511 total_kb=255947
12-09 17:50:02.536 24396 24866 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=103533 inflight=2 cp1_ms=30 cp_ms=30 trim_ms=411 total_ms=443
12-09 17:50:02.570 24396 24861 I ChatStatPerf: rootcp.trim files=2511 total_kb=255947
12-09 17:50:02.570 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=124951 inflight=1 cp1_ms=27 cp_ms=28 trim_ms=303 total_ms=332
12-09 17:50:02.601 24396 24860 I ChatStatPerf: rootcp.trim files=2511 total_kb=255947
12-09 17:50:02.602 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=157299 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=300 total_ms=343
12-09 17:50:02.649 24396 24464 I ChatStatPerf: rootcp.trim files=2511 total_kb=255947
12-09 17:50:02.649 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=133463 inflight=2 cp1_ms=48 cp_ms=48 trim_ms=324 total_ms=374
12-09 17:50:02.805 24396 24464 I ChatStatPerf: rootcp.trim files=2512 total_kb=256105
12-09 17:50:02.858 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=160771 inflight=1 cp1_ms=31 cp_ms=31 trim_ms=104 total_ms=136
12-09 17:50:02.968 24396 24860 I ChatStatPerf: rootcp.trim files=2511 total_kb=256085
12-09 17:50:03.024 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=185197 inflight=1 cp1_ms=37 cp_ms=37 trim_ms=98 total_ms=136
12-09 17:50:03.054 24396 24464 I ChatStatPerf: rootcp.trim files=2511 total_kb=256192
12-09 17:50:03.104 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=211997 inflight=1 cp1_ms=35 cp_ms=35 trim_ms=97 total_ms=135
12-09 17:50:06.194 24962 24962 I ChatStatPerf: measurement S3 run=1 event=scroll3
12-09 17:50:06.654 24396 24464 I ChatStatPerf: rootcp.trim files=2510 total_kb=256157
12-09 17:50:06.710 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=168450 inflight=1 cp1_ms=30 cp_ms=30 trim_ms=97 total_ms=128
12-09 17:50:06.765 24396 24860 I ChatStatPerf: rootcp.trim files=2511 total_kb=256565
12-09 17:50:06.816 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=197874 inflight=2 cp1_ms=36 cp_ms=36 trim_ms=182 total_ms=219
12-09 17:50:06.881 24396 24861 I ChatStatPerf: rootcp.trim files=2507 total_kb=256428
12-09 17:50:06.934 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=136516 inflight=2 cp1_ms=32 cp_ms=32 trim_ms=279 total_ms=312
12-09 17:50:06.984 24396 24866 I ChatStatPerf: rootcp.trim files=2505 total_kb=257245
12-09 17:50:07.036 24396 24866 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=288177 inflight=1 cp1_ms=23 cp_ms=24 trim_ms=337 total_ms=362
12-09 17:50:07.082 24396 24495 I ChatStatPerf: rootcp.trim files=2495 total_kb=256426
12-09 17:50:07.136 24396 24495 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=362564 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=395 total_ms=431
12-09 17:50:07.181 24396 24859 I ChatStatPerf: rootcp.trim files=2490 total_kb=255926
12-09 17:50:07.182 24396 24859 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=111518 inflight=2 cp1_ms=36 cp_ms=36 trim_ms=416 total_ms=454
12-09 17:50:07.222 24396 24464 I ChatStatPerf: rootcp.trim files=2490 total_kb=255926
12-09 17:50:07.223 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=1028063 inflight=1 cp1_ms=28 cp_ms=28 trim_ms=374 total_ms=403
12-09 17:50:07.279 24396 24466 I ChatStatPerf: rootcp.trim files=2490 total_kb=255926
12-09 17:50:07.287 24396 24466 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=269258 inflight=1 cp1_ms=22 cp_ms=22 trim_ms=402 total_ms=441
12-09 17:50:07.358 24396 24858 I ChatStatPerf: rootcp.trim files=2490 total_kb=255926
12-09 17:50:07.360 24396 24858 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=51941 inflight=2 cp1_ms=44 cp_ms=44 trim_ms=453 total_ms=498
12-09 17:50:07.395 24396 24860 I ChatStatPerf: rootcp.trim files=2490 total_kb=255926
12-09 17:50:07.395 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=128568 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=440 total_ms=467
12-09 17:50:07.439 24396 24465 I ChatStatPerf: rootcp.trim files=2490 total_kb=255926
12-09 17:50:07.439 24396 24465 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=262932 inflight=1 cp1_ms=25 cp_ms=25 trim_ms=447 total_ms=473
12-09 17:50:07.483 24396 24861 I ChatStatPerf: rootcp.trim files=2492 total_kb=256168
12-09 17:50:07.535 24396 24861 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=100459 inflight=1 cp1_ms=23 cp_ms=23 trim_ms=495 total_ms=519
12-09 17:50:07.568 24396 24464 I ChatStatPerf: rootcp.trim files=2491 total_kb=256211
12-09 17:50:07.619 24396 24464 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=68654 inflight=1 cp1_ms=29 cp_ms=29 trim_ms=205 total_ms=235
12-09 17:50:07.654 24396 24858 I ChatStatPerf: rootcp.trim files=2488 total_kb=255911
12-09 17:50:07.654 24396 24858 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=178959 inflight=1 cp1_ms=27 cp_ms=27 trim_ms=209 total_ms=237
12-09 17:50:07.698 24396 24860 I ChatStatPerf: rootcp.trim files=2488 total_kb=255911
12-09 17:50:07.698 24396 24860 I ChatStatPerf: rootcp.miss kind=image ok=true bytes=248626 inflight=1 cp1_ms=29 cp_ms=29 trim_ms=203 total_ms=233
```
