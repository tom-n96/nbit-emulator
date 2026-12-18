# Local performance measurements

The [post-upgrade sample](paging-benchmark.csv) is a single run with the dedicated address unit and sparse memory. The optimized 64-bit loop measured 18.13 million instructions/s and 0.000 allocated bytes per instruction at the displayed precision. This loop measures instruction fetch from low memory and register arithmetic. It does not measure sparse random reads or page creation.

## Historical results before the paging upgrade

Medians from three JVM runs per version on macOS arm64, Java 21.0.7 with a 512 MiB maximum heap. The baseline is the previous gate-based Java port with BigInteger register storage. Both versions use the same instruction sequence and timing windows. The legacy ADD calls the original Alu74181.execute API. The new ADD writes into a reusable register. Values are millions of operations per second.

## Instruction loop

| Bits | Before | Gate | Optimized | Lookahead | Native | Optimized vs before |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 16 | 3.683 | 16.372 | 31.932 | 30.336 | 66.738 | 8.67× |
| 64 | 4.304 | 8.637 | 16.742 | 15.741 | 65.167 | 3.89× |
| 128 | 2.850 | 5.278 | 9.364 | 9.132 | 51.594 | 3.29× |
| 256 | 1.710 | 2.952 | 5.232 | 5.521 | 37.714 | 3.06× |
| 1024 | 0.496 | 0.809 | 1.435 | 1.574 | 14.614 | 2.90× |
| 4096 | 0.130 | 0.211 | 0.371 | 0.414 | 4.804 | 2.86× |

## Full-width ADD

| Bits | Before | Gate | Optimized | Lookahead | Native | Optimized vs before |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 16 | 7.212 | 36.137 | 60.016 | 53.785 | 191.231 | 8.32× |
| 64 | 5.455 | 9.659 | 17.113 | 17.372 | 193.471 | 3.14× |
| 128 | 3.059 | 4.767 | 9.757 | 8.756 | 115.628 | 3.19× |
| 256 | 1.544 | 2.391 | 4.773 | 5.057 | 71.949 | 3.09× |
| 1024 | 0.392 | 0.596 | 1.145 | 1.307 | 17.419 | 2.92× |
| 4096 | 0.097 | 0.152 | 0.285 | 0.342 | 4.281 | 2.94× |

## Allocated bytes per instruction

| Bits | Before | Gate | Optimized | Lookahead | Native |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 16 | 747.472 | 0.000 | 0.000 | 0.000 | 0.000 |
| 64 | 993.014 | 0.000 | 0.000 | 0.000 | 0.000 |
| 128 | 1317.012 | 0.000 | 0.000 | 0.000 | 0.000 |
| 256 | 1964.987 | 0.000 | 0.000 | 0.000 | 0.000 |
| 1024 | 5853.059 | 0.000 | 0.000 | 0.000 | 0.000 |
| 4096 | 21404.947 | 0.000 | 0.000 | 0.000 | 0.000 |

Allocation figures exclude initialization and the UI. Zero means zero at the displayed precision. Small differences between configurations can reflect JVM warmup and other activity on the machine. [Raw results](measurements.csv) include allocation and throughput for both workloads.
