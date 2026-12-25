# LinkChi: mã mẫu phần lõi

- `Core.kt`: domain, port, application (Kotlin 2.1.0, kotlinx-coroutines).
- `AesBackupCodec.kt`: mã hóa tệp sao lưu.
- `Test.kt`: 62 phép thử với các cổng thay thế.
- `schema.sql`, `sqltest.py`: lược đồ và 8 phép thử trên SQLite.

Chạy, với KOTLINC là thư mục cài Kotlin:

    kotlinc Core.kt AesBackupCodec.kt Test.kt -cp $KOTLINC/lib/kotlinx-coroutines-core-jvm.jar -include-runtime -d t.jar
    java -cp t.jar:$KOTLINC/lib/kotlinx-coroutines-core-jvm.jar vn.linkchi.core.TestKt
    python3 sqltest.py

Trên Windows, thay dấu `:` trong lệnh java bằng `;`.
Chưa có mã Android (màn hình, Room, deeplink, hẹn giờ, đọc QR).
