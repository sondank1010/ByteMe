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
