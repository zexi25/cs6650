import os
import pandas as pd
import matplotlib.pyplot as plt

def find_csv(filename):
    candidates = [
        filename,
        os.path.join("client-part2", filename),
        os.path.expanduser(f"~/cs6650/assignments/assignment1/{filename}"),
        os.path.expanduser(f"~/cs6650/assignments/assignment1/client-part2/{filename}"),
    ]
    for path in candidates:
        if os.path.exists(path):
            return path
    raise FileNotFoundError(f"找不到文件: {filename}，请检查所在目录。")

# 1. 读取数据
go_df = pd.read_csv(find_csv("go_10x30_throughput_per_sec.csv"))
java_df = pd.read_csv(find_csv("java_10x30_throughput_per_sec.csv"))

# 去掉最后一两秒未满整秒的尾部采样点，避免折线末尾出现人工断崖下跌
go_df = go_df.iloc[:-1]
java_df = java_df.iloc[:-1]

# 2. 设置图表样式与高清画布
plt.figure(figsize=(11, 5.5), dpi=300)
plt.style.use("seaborn-v0_8-whitegrid")

# 3. 绘制双曲线（主曲线 + 5秒滑动平均线）
plt.plot(go_df["second"], go_df["requests_per_sec"],
         color="#00ADD8", alpha=0.35, linewidth=1.2, label="Go (Gin) - Raw/sec")
plt.plot(go_df["second"], go_df["requests_per_sec"].rolling(5, min_periods=1).mean(),
         color="#007D9C", linewidth=2.4, label="Go (Gin) - 5s Moving Avg")

plt.plot(java_df["second"], java_df["requests_per_sec"],
         color="#F89820", alpha=0.35, linewidth=1.2, label="Java (Tomcat 9) - Raw/sec")
plt.plot(java_df["second"], java_df["requests_per_sec"].rolling(5, min_periods=1).mean(),
         color="#D96B00", linewidth=2.4, linestyle="--", label="Java (Tomcat 9) - 5s Moving Avg")

# 4. 标注关键阶段与参考线
plt.axvline(x=58, color="#666666", linestyle=":", linewidth=1.3)
plt.text(61, 2150, "Ramp-up Complete (300 Threads Active @ 58s)", fontsize=9.5, color="#444444")

plt.axhline(y=2000, color="#2E7D32", linestyle="-.", linewidth=1.1, alpha=0.7)
plt.text(5, 2030, "Target Peak Benchmark (~2,000 req/s)", fontsize=9, color="#2E7D32")

# 5. 图表标题与坐标轴
plt.title("Throughput Over Time: Go (Gin) vs. Java (Tomcat 9) [10x30 Threads, 600k Requests]",
          fontsize=13, fontweight="bold", pad=14)
plt.xlabel("Elapsed Time (seconds)", fontsize=11)
plt.ylabel("Throughput (requests / second)", fontsize=11)
plt.ylim(0, max(go_df["requests_per_sec"].max(), java_df["requests_per_sec"].max()) * 1.15)
plt.legend(loc="lower right", frameon=True, fontsize=9.5)

plt.tight_layout()
output_img = "throughput_comparison_10x30.png"
plt.savefig(output_img, dpi=300)
print(f"高清折线图已成功保存至: {os.path.abspath(output_img)}")