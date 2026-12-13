package main

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/go-sql-driver/mysql"
	"github.com/google/uuid"
)

type AlbumProfile struct {
	Artist string `json:"artist"`
	Title  string `json:"title"`
	Year   string `json:"year"`
}

type ImageMetaData struct {
	AlbumID   string `json:"albumID"`
	ImageSize string `json:"imageSize"`
}

type ErrorMsg struct {
	Msg string `json:"msg"`
}

var db *sql.DB

func initDB() {
	cfg := mysql.NewConfig()
	cfg.User = getEnv("DB_USER", "root")
	cfg.Passwd = os.Getenv("DB_PASS") // 密码直接放这里，无论包含 @ : / # ? 都无需转义
	cfg.Net = "tcp"
	cfg.Addr = getEnv("DB_ADDR", "127.0.0.1:3306")
	cfg.DBName = getEnv("DB_NAME", "album_store")
	cfg.ParseTime = true
	cfg.TLSConfig = "true"

	var err error
	db, err = sql.Open("mysql", cfg.FormatDSN())
	if err != nil {
		log.Fatalf("Failed to open DB: %v", err)
	}

	// 连接池配置：多实例部署时注意总连接数不要超过 MySQL max_connections
	maxOpenConns := getEnvAsInt("DB_MAX_OPEN_CONNS", 25)
	maxIdleConns := getEnvAsInt("DB_MAX_IDLE_CONNS", 25)

	db.SetMaxOpenConns(maxOpenConns)
	db.SetMaxIdleConns(maxIdleConns)
	db.SetConnMaxLifetime(5 * time.Minute)

	if err = db.Ping(); err != nil {
		log.Fatalf("Failed to ping DB: %v", err)
	}
	log.Printf("Connected to MySQL (MaxOpenConns=%d, MaxIdleConns=%d)", maxOpenConns, maxIdleConns)
}

func getEnv(key, fallback string) string {
	if val, ok := os.LookupEnv(key); ok && val != "" {
		return val
	}
	return fallback
}

func getEnvAsInt(name string, defaultVal int) int {
	if valStr, exists := os.LookupEnv(name); exists {
		if val, err := strconv.Atoi(valStr); err == nil {
			return val
		}
	}
	return defaultVal
}

// POST /albums
func postAlbum(c *gin.Context) {
	// 1. 读取 multipart 表单中的 image 文件
	fileHeader, err := c.FormFile("image")
	if err != nil {
		c.JSON(http.StatusBadRequest, ErrorMsg{Msg: "Missing or invalid image file"})
		return
	}

	file, err := fileHeader.Open()
	if err != nil {
		c.JSON(http.StatusInternalServerError, ErrorMsg{Msg: "Failed to read image stream"})
		return
	}
	defer file.Close()

	imageBytes, err := io.ReadAll(file)
	if err != nil {
		c.JSON(http.StatusInternalServerError, ErrorMsg{Msg: "Failed to read image bytes"})
		return
	}
	imageSize := len(imageBytes)

	// 2. 解析 profile JSON 字段
	profileStr := c.PostForm("profile")
	if profileStr == "" {
		c.JSON(http.StatusBadRequest, ErrorMsg{Msg: "Missing profile JSON"})
		return
	}

	var profile AlbumProfile
	if err := json.Unmarshal([]byte(profileStr), &profile); err != nil {
		c.JSON(http.StatusBadRequest, ErrorMsg{Msg: "Invalid profile JSON format"})
		return
	}

	// 3. 生成唯一 albumID 并持久化写入 MySQL
	albumID := uuid.New().String()
	_, err = db.Exec(
		"INSERT INTO albums (album_id, artist, title, year, image_size, image_data) VALUES (?, ?, ?, ?, ?, ?)",
		albumID, profile.Artist, profile.Title, profile.Year, imageSize, imageBytes,
	)
	if err != nil {
		log.Printf("DB Insert Error: %v", err)
		c.JSON(http.StatusInternalServerError, ErrorMsg{Msg: "Database write failed"})
		return
	}

	// 4. 返回 200 OK 与 ImageMetaData
	c.JSON(http.StatusOK, ImageMetaData{
		AlbumID:   albumID,
		ImageSize: strconv.Itoa(imageSize),
	})
}

// GET /albums/:albumID
func getAlbumByID(c *gin.Context) {
	albumID := c.Param("albumID")
	if albumID == "" {
		c.JSON(http.StatusBadRequest, ErrorMsg{Msg: "Invalid albumID"})
		return
	}

	var profile AlbumProfile
	err := db.QueryRow(
		"SELECT artist, title, year FROM albums WHERE album_id = ?",
		albumID,
	).Scan(&profile.Artist, &profile.Title, &profile.Year)

	if err == sql.ErrNoRows {
		c.JSON(http.StatusNotFound, ErrorMsg{Msg: "Album not found"})
		return
	} else if err != nil {
		log.Printf("DB Query Error: %v", err)
		c.JSON(http.StatusInternalServerError, ErrorMsg{Msg: "Database read failed"})
		return
	}

	c.JSON(http.StatusOK, profile)
}

func main() {
	gin.SetMode(gin.ReleaseMode)
	initDB()
	defer db.Close()

	r := gin.New()
	r.Use(gin.Recovery())

	// 健康检查接口（供 Nginx / 负载均衡器探测使用）
	r.GET("/health", func(c *gin.Context) {
		c.String(http.StatusOK, "OK")
	})

	r.POST("/albums", postAlbum)
	r.GET("/albums/:albumID", getAlbumByID)

	port := os.Getenv("PORT")
	if port == "" {
		port = "8080"
	}
	fmt.Printf("Go-Gin A2 Server listening on :%s\n", port)
	if err := r.Run(":" + port); err != nil {
		log.Fatal(err)
	}
}
