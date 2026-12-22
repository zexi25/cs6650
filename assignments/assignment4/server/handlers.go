package main

import (
	"database/sql"
	"encoding/json"
	"io"
	"log"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"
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

// POST /albums
func postAlbum(c *gin.Context) {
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

	registerAlbum(albumID)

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

// POST /review/:likeornot/:albumID
func postReview(c *gin.Context) {
	likeOrNot := c.Param("likeornot")
	albumID := c.Param("albumID")

	if (likeOrNot != "like" && likeOrNot != "dislike") || albumID == "" {
		c.JSON(http.StatusBadRequest, ErrorMsg{Msg: "Invalid review parameters"})
		return
	}

	err := rmqPool.PublishReview(c.Request.Context(), ReviewMessage{
		AlbumID:    albumID,
		ReviewType: likeOrNot,
	})
	if err != nil {
		log.Printf("RabbitMQ Publish Error: %v", err)
		c.JSON(http.StatusInternalServerError, ErrorMsg{Msg: "Failed to enqueue review"})
		return
	}

	c.JSON(http.StatusCreated, gin.H{"msg": "review queued"})
}

type LikesResponse struct {
	Likes    string `json:"likes"`
	Dislikes string `json:"dislikes"`
}

// GET /review/:albumID
func getReview(c *gin.Context) {
	albumID := c.Param("albumID")

	// albumID 由 postAlbum 生成 UUID，格式不对直接 400
	if _, err := uuid.Parse(albumID); err != nil {
		c.JSON(http.StatusBadRequest, ErrorMsg{Msg: "Invalid albumID"})
		return
	}

	// cache hit: 直接返回内存计数，不打 DB
	if reviewCacheEnabled {
		if likes, dislikes, ok := getCachedReviewCounts(albumID); ok {
			c.JSON(http.StatusOK, LikesResponse{
				Likes:    strconv.FormatInt(likes, 10),
				Dislikes: strconv.FormatInt(dislikes, 10),
			})
			return
		}
	}

	// 以 albums 表为准 LEFT JOIN：
	// album 不存在 → 无行 → 404
	// album 存在但 review 还在队列里 → COUNT 为 0 → 返回 0/0
	var likes, dislikes int64
	err := db.QueryRowContext(c.Request.Context(), `
		SELECT
			COUNT(CASE WHEN r.review_type = 'like' THEN 1 END),
			COUNT(CASE WHEN r.review_type = 'dislike' THEN 1 END)
		FROM albums a
		LEFT JOIN album_reviews r ON r.album_id = a.album_id
		WHERE a.album_id = ?
		GROUP BY a.album_id`, albumID).Scan(&likes, &dislikes)

	if err == sql.ErrNoRows {
		c.JSON(http.StatusNotFound, ErrorMsg{Msg: "Album not found"})
		return
	} else if err != nil {
		log.Printf("DB Query Error: %v", err)
		c.JSON(http.StatusInternalServerError, ErrorMsg{Msg: "Database read failed"})
		return
	}

	// DB 查询成功后回填 cache（放在 c.JSON 返回之前）
	if reviewCacheEnabled {
		storeReviewCounts(albumID, likes, dislikes)
	}

	// API 规格里 likes/dislikes 是 string
	c.JSON(http.StatusOK, LikesResponse{
		Likes:    strconv.FormatInt(likes, 10),
		Dislikes: strconv.FormatInt(dislikes, 10),
	})
}
