package main

import (
	"log"
	"os"
	"sync"
)

type reviewCounts struct {
	likes    int64
	dislikes int64
}

var (
	reviewCacheEnabled = os.Getenv("REVIEW_CACHE") == "on"
	countsMu           sync.RWMutex
	counts             = make(map[string]*reviewCounts)
)

// 启动时从 DB 预加载所有 album 的计数，避免重启后内存为空
func initReviewCounts() error {
	if !reviewCacheEnabled {
		log.Printf("Review cache disabled (REVIEW_CACHE != on)")
		return nil
	}

	rows, err := db.Query(`
		SELECT a.album_id,
			COUNT(CASE WHEN r.review_type = 'like' THEN 1 END),
			COUNT(CASE WHEN r.review_type = 'dislike' THEN 1 END)
		FROM albums a
		LEFT JOIN album_reviews r ON r.album_id = a.album_id
		GROUP BY a.album_id`)
	if err != nil {
		return err
	}
	defer rows.Close()

	loaded := 0
	for rows.Next() {
		var albumID string
		var c reviewCounts
		if err := rows.Scan(&albumID, &c.likes, &c.dislikes); err != nil {
			return err
		}
		counts[albumID] = &c
		loaded++
	}
	if err := rows.Err(); err != nil {
		return err
	}
	log.Printf("Review cache enabled, preloaded %d albums", loaded)
	return nil
}

// 新 album 创建后登记 0/0
func registerAlbum(albumID string) {
	if !reviewCacheEnabled {
		return
	}
	countsMu.Lock()
	defer countsMu.Unlock()
	if _, ok := counts[albumID]; !ok {
		counts[albumID] = &reviewCounts{}
	}
}

// consumer 写 DB 成功后调用；条目不存在则不创建，避免部分计数
func incrementReviewCount(albumID, reviewType string) {
	if !reviewCacheEnabled {
		return
	}
	countsMu.Lock()
	defer countsMu.Unlock()
	c, ok := counts[albumID]
	if !ok {
		return
	}
	if reviewType == "like" {
		c.likes++
	} else if reviewType == "dislike" {
		c.dislikes++
	}
}

func getCachedReviewCounts(albumID string) (int64, int64, bool) {
	countsMu.RLock()
	defer countsMu.RUnlock()
	c, ok := counts[albumID]
	if !ok {
		return 0, 0, false
	}
	return c.likes, c.dislikes, true
}

func storeReviewCounts(albumID string, likes, dislikes int64) {
	countsMu.Lock()
	defer countsMu.Unlock()
	if _, ok := counts[albumID]; !ok {
		counts[albumID] = &reviewCounts{likes: likes, dislikes: dislikes}
	}
}
