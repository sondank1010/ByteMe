# 📦 Cấu Trúc Kiểm Thử Tải ByteMe Trên Kaggle

Dự án đã được phân chia rõ ràng thành 2 thư mục:

```
kaggle/
├── dataset/             <--- Thư mục dùng để upload tạo Kaggle Dataset (không commit, tạo ở bước 0)
│   ├── application.jar  (Spring Boot Java 21 build artifact)
│   ├── schema.sql       (bản sao src/main/resources/db/schema.sql)
│   └── seed.sql         (bản sao src/main/resources/db/seed.sql)
│
└── script/              <--- Các kịch bản test & notebook
    ├── byteme_kaggle_benchmark.ipynb  (Notebook: cài MySQL/Java/k6, chạy server, chạy k6, vẽ biểu đồ)
    └── README.md                      (File hướng dẫn này)
```

---

## 🚀 Hướng Dẫn Sử Dụng Nhanh

### 0. Chuẩn bị thư mục dataset
Các file trong `kaggle/dataset/` không được commit. Build jar từ code hiện tại rồi copy cùng schema/seed:

```sh
./mvnw -DskipTests package
mkdir -p kaggle/dataset
cp target/application.jar src/main/resources/db/schema.sql src/main/resources/db/seed.sql kaggle/dataset/
```

> **Lưu ý:** schema đã được rút gọn cho phase 1 (bỏ cột `version`, CHECK, cột generated,
> view `order_totals` và các index tối ưu). Nếu đã có dataset `byteme-dataset` từ trước,
> phải build lại jar và **upload lại cả ba file** `application.jar`, `schema.sql`, `seed.sql`
> (Kaggle: mở dataset ➔ **New Version**) để jar và schema cùng phiên bản; jar cũ vẫn ánh xạ cột `version` nên lỗi với schema mới.

### 1. Upload Dataset lên Kaggle
1. Vào [Kaggle Datasets](https://www.kaggle.com/datasets) ➔ Nhấn **New Dataset**.
2. Đặt tên Dataset: `byteme-dataset`.
3. Kéo thả toàn bộ các file trong thư mục `kaggle/dataset` (hoặc nén thư mục `kaggle/dataset` lại rồi kéo thả lên).
4. Nhấn **Create**.

### 2. Tạo Notebook và Chạy
1. Vào Kaggle Notebooks ➔ Nhấn **New Notebook** (hoặc chọn **File ➔ Upload Notebook** và chọn file `kaggle/script/byteme_kaggle_benchmark.ipynb`).
2. Ở cột **Notebook Settings** (bên phải):
   * **Accelerator**: Chọn **None** (CPU để có 4 vCPUs và 30 GB RAM).
   * **Internet**: Bật **ON** (bắt buộc).
3. Nhấn **+ Add Input** ở góc trên bên phải ➔ Chọn tab **Your Datasets** ➔ Add dataset `byteme-dataset` vừa tạo.
4. Bấm **Run All** để chạy toàn bộ quá trình kiểm thử tải và xem biểu đồ kết quả.
<<<<<<< Updated upstream
=======

---

## ⚡ Flash sale: so sánh trước/sau cải tiến luồng đặt đơn

Notebook `byteme_flash_sale.ipynb` chạy **cả hai bản jar trên cùng một máy Kaggle CPU** và bắn `POST /api/orders`
bằng k6 (2.000 khách, 200 VUs, món hot 200 suất), sau đó đếm trực tiếp trong MySQL: số đơn tạo, đã bán, tồn còn,
**oversell** và **lost update**.

### Chuẩn bị dataset (thêm 2 jar)

```powershell
# Jar "sau": từ code hiện tại
.\mvnw.cmd -DskipTests package
Copy-Item target\application.jar kaggle\dataset\application-after.jar

# Jar "trước": build từ commit gốc 510f641 trong một worktree riêng
git worktree add ..\byteme-before 510f641
Push-Location ..\byteme-before; .\mvnw.cmd -DskipTests package; Pop-Location
Copy-Item ..\byteme-before\target\application.jar kaggle\dataset\application-before.jar

Copy-Item src\main\resources\db\schema.sql, src\main\resources\db\seed.sql kaggle\dataset\
```

Upload `application-before.jar`, `application-after.jar`, `schema.sql`, `seed.sql` thành một dataset, mở
`byteme_flash_sale.ipynb`, Add Input dataset đó, Accelerator **None**, Internet **ON**, rồi **Run All**.
Kết quả: `flash_sale_results.csv`, `flash_sale_report.png` trong tab Output.

## Benchmark pha 2 của Người 1

`byteme_phase2_benchmark.ipynb` chạy hai bản ByteMe trong cùng một phiên Kaggle CPU. Notebook cài Java 21, MySQL,
OpenSSL và k6. `phase2_benchmark.py` khởi động từng bản, tạo DB tạm từ `schema.sql` và `seed.sql` trong chính jar,
chạy k6 và thu Actuator. Mỗi vòng chạy bản trước rồi tới bản sau. Có 3 vòng, warm-up trước từng nhóm tải.

### Chuẩn bị và chạy

1. Từ thư mục repo trên Windows, chạy `powershell -ExecutionPolicy Bypass -File kaggle/script/prepare-phase2-dataset.ps1`.
   Script build mốc trước `510f641` và mã nguồn hiện tại vào `kaggle/dataset/phase2/`, kèm kịch bản và metadata commit.
2. Tạo Kaggle Dataset riêng tư từ các file trong thư mục `phase2/`. Mở notebook `byteme_phase2_benchmark.ipynb`,
   thêm dataset qua **Add Input**, chọn **Accelerator → None**, bật **Internet** rồi chọn **Run All** hoặc **Save Version → Run All**.
3. Mở tab **Output** của lần chạy và tải thư mục `byteme-phase2-<UTC timestamp>`. Sau khi xác nhận đủ 3 vòng,
   lưu `comparison.csv`, `per-run.csv` và `metadata.json` vào `kaggle/results/phase2-benchmark/` để báo cáo.

### Kịch bản và kết quả

- **Đọc** chạy 20 vòng/giây trong 60 giây. Một vòng gọi danh sách món theo danh mục, tìm từ `phở` và lấy trang 5 đơn
  có món bằng token nhân viên. Bộ đếm `dropped_iterations` ghi số vòng k6 không phát được ở mức tải đã đặt.
- **Login** chạy riêng 25 request/giây trong 60 giây. Hạn mức IP/email được đặt cao như nhau cho cả hai bản để đo được
  hành vi của hạn mức theo instance và bulkhead ở bản pha 2. CSV ghi riêng HTTP `200`, `429`, `503` và lỗi khác.
- `per-run.csv` có P95 của các phản hồi `200`, tỷ lệ `non_200`, RPS tính theo thời lượng phát tải và số đo Actuator từng lượt.
  `comparison.csv` lấy trung vị của các lượt cho mỗi API và phiên bản. `runs_with_200` cho biết có bao nhiêu lượt đóng góp P95.
- Mỗi thư mục lượt có `read-k6.csv`, `login-k6.csv`, `*-metrics.csv` và log server. Actuator lấy CPU tiến trình Java,
  kết nối Hikari active/idle/pending/max và bộ đếm/thời gian của phản hồi `200` theo từng route. `metadata.json` ghi commit,
  SHA-256 của jar, phiên bản công cụ và thông số tải.
>>>>>>> Stashed changes
