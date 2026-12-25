# SözMüZiK KliP AI
MP3 + şarkı sözünden yapay zekâ ile sahne sahne müzik klibi üreten Android uygulaması (ViRTuS).

Akış: ses analizi (süre + ritim) → söz zamanlama (LRC / Gemini ses) → ritme oturan sahneler → Gemini Nano veya Gemini API ile sözlerin anlam ve duygusunu yorumlayan sahne istemleri → Nano Banana / Pollinations görselleri → cihazda video (Ken Burns, geçiş, ritim nabzı, karaoke altyazı) → galeriye kayıt + paylaşım metni.

APK: GitHub Actions → "APK" iş akışı → SozKlip-apk.

İmza: her sürüm iki anahtarla imzalanır (`tools/imzala.sh`): Android 12 ve altı eski anahtarı, 13 ve üstü yeni anahtarı görür. Anahtarlar depoda değil, GitHub Actions gizli değeri `IMZA_PAKETI` içindedir. Sürümü yalnız Actions yayınlar; tek anahtarla imzalı APK yayınlanırsa Android 13+ cihazlar bir daha güncellenemez.
