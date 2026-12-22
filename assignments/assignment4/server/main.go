package main

import (
	"database/sql"
	"fmt"
	"log"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/go-sql-driver/mysql"
)

var (
	db      *sql.DB
	rmqPool *ChannelPool
)

func initDB() {
	cfg := mysql.NewConfig()
	cfg.User = getEnv("DB_USER", "root")
	cfg.Passwd = os.Getenv("DB_PASS")
	cfg.Net = "tcp"
	cfg.Addr = getEnv("DB_ADDR", "127.0.0.1:3306")
	cfg.DBName = getEnv("DB_NAME", "album_store")
	cfg.ParseTime = true
	cfg.TLSConfig = getEnv("DB_TLS", "true")

	var err error
	db, err = sql.Open("mysql", cfg.FormatDSN())
	if err != nil {
		log.Fatalf("Failed to open DB: %v", err)
	}

	maxOpenConns := getEnvAsInt("DB_MAX_OPEN_CONNS", 50)
	maxIdleConns := getEnvAsInt("DB_MAX_IDLE_CONNS", 50)

	db.SetMaxOpenConns(maxOpenConns)
	db.SetMaxIdleConns(maxIdleConns)
	db.SetConnMaxLifetime(5 * time.Minute)

	if err = db.Ping(); err != nil {
		log.Fatalf("Failed to ping DB: %v", err)
	}
	log.Printf("Connected to MySQL (MaxOpenConns=%d, MaxIdleConns=%d)", maxOpenConns, maxIdleConns)
}

func initRabbitMQ() {
	amqpURL := getEnv("RMQ_URL", "amqp://guest:guest@localhost:5672/")
	poolSize := getEnvAsInt("RMQ_POOL_SIZE", 32)
	consumerCount := getEnvAsInt("RMQ_CONSUMERS", 16)

	var err error
	rmqPool, err = NewChannelPool(amqpURL, poolSize)
	if err != nil {
		log.Fatalf("Failed to init RabbitMQ ChannelPool: %v", err)
	}
	log.Printf("Connected to RabbitMQ (ChannelPoolSize=%d)", poolSize)

	if err := StartConsumers(rmqPool.GetConnection(), db, consumerCount); err != nil {
		log.Fatalf("Failed to start RabbitMQ consumers: %v", err)
	}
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

func main() {
	gin.SetMode(gin.ReleaseMode)
	initDB()
	defer db.Close()

	if err := initReviewCounts(); err != nil {
		log.Fatalf("Failed to init review cache: %v", err)
	}

	initRabbitMQ()
	defer rmqPool.Close()

	r := gin.New()
	r.Use(gin.Recovery())

	r.GET("/health", func(c *gin.Context) {
		c.String(http.StatusOK, "OK")
	})

	r.POST("/albums", postAlbum)
	r.GET("/albums/:albumID", getAlbumByID)
	r.POST("/review/:likeornot/:albumID", postReview)
	r.GET("/review/:albumID", getReview)

	port := getEnv("PORT", "8080")
	fmt.Printf("Go-Gin A3 Server listening on :%s\n", port)
	if err := r.Run(":" + port); err != nil {
		log.Fatal(err)
	}
}
