# Image payload benchmark (measured)

JPEG sizes: Pillow/LANCZOS on a deterministic synthetic 1080x2400 screen at the exact scales [CoordinateMapper.targetSize] applies. base64 and request assembly times measured per run in the JVM unit test.

| longest edge | quality | scaled | JPEG bytes | base64 chars | base64 ms | assemble ms |
|---:|---:|---:|---:|---:|---:|---:|
| 1024 | 80 | 460x1024 | 51140 | 68188 | 2 | 0 |
| 1024 | 70 | 460x1024 | 38437 | 51252 | 1 | 0 |
| 768 | 80 | 345x768 | 30483 | 40644 | 1 | 0 |
| 768 | 70 | 345x768 | 23834 | 31780 | 0 | 0 |
| 640 | 80 | 288x640 | 20830 | 27776 | 0 | 0 |
| 640 | 70 | 288x640 | 16981 | 22644 | 0 | 0 |

**Default-to-default payload: 51140 → 23834 bytes (-53.4%), base64 68188 → 31780 chars.

Vision prompt cost scales with pixels: 768 px is 56.3% of the 1024 px pixel count, 640 px is 39.1% (the dominant lever on a low-end CPU prefill).
