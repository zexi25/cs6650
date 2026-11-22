package main

import (
	"encoding/json"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"
)

type AlbumProfile struct {
	Artist string `json:"artist"`
	Title  string `json:"title"`
	Year   string `json:"year"`
}

func main() {
	// 压测时关闭 Gin 逐条请求控制台日志输出，避免终端 I/O 拖慢吞吐量
	gin.SetMode(gin.ReleaseMode)
	r := gin.New()
	r.Use(gin.Recovery())

	// 1. POST /albums (multipart/form-data: image + profile JSON)
	r.POST("/albums", func(c *gin.Context) {
		// 校验 image 文件字段
		fileHeader, err := c.FormFile("image")
		if err != nil || fileHeader == nil {
			c.JSON(http.StatusBadRequest, gin.H{"msg": "missing or invalid image file"})
			return
		}

		// 校验 profile JSON 字段
		profileStr := c.PostForm("profile")
		if profileStr == "" {
			c.JSON(http.StatusBadRequest, gin.H{"msg": "missing profile field"})
			return
		}

		var profile AlbumProfile
		if err := json.Unmarshal([]byte(profileStr), &profile); err != nil {
			c.JSON(http.StatusBadRequest, gin.H{"msg": "invalid profile JSON format"})
			return
		}
		if profile.Artist == "" || profile.Title == "" || profile.Year == "" {
			c.JSON(http.StatusBadRequest, gin.H{"msg": "profile missing required fields"})
			return
		}

		// Stub 返回固定 albumID 和真实图片字节大小
		c.JSON(http.StatusOK, gin.H{
			"albumID":   "1",
			"imageSize": strconv.FormatInt(fileHeader.Size, 10),
		})
	})

	// 2. GET /albums/:albumID
	r.GET("/albums/:albumID", func(c *gin.Context) {
		albumID := c.Param("albumID")
		if albumID == "" {
			c.JSON(http.StatusBadRequest, gin.H{"msg": "invalid albumID"})
			return
		}

		// Stub 返回 Swagger 示例中的固定专辑元数据
		c.JSON(http.StatusOK, AlbumProfile{
			Artist: "Sex Pistols",
			Title:  "Never Mind The Bollocks!",
			Year:   "1977",
		})
	})

	// 监听 8081 端口（避免和 Tomcat 的 8080 端口冲突，方便同时运行对比压测）
	r.Run(":8081")
}