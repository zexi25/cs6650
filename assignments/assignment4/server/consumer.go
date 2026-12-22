package main

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"log"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"
)

func StartConsumers(conn *amqp.Connection, db *sql.DB, workerCount int) error {
	for i := 0; i < workerCount; i++ {
		ch, err := conn.Channel()
		if err != nil {
			return err
		}
		if err := ch.Qos(50, 0, false); err != nil {
			return err
		}

		msgs, err := ch.Consume(
			QueueName,
			fmt.Sprintf("review-worker-%d", i),
			false, // autoAck = false，写库成功后再手动 Ack
			false,
			false,
			false,
			nil,
		)
		if err != nil {
			return err
		}

		go func(workerID int, deliveries <-chan amqp.Delivery) {
			for d := range deliveries {
				var msg ReviewMessage
				if err := json.Unmarshal(d.Body, &msg); err != nil {
					log.Printf("[Worker %d] Invalid JSON payload, dropping: %v", workerID, err)
					_ = d.Ack(false)
					continue
				}

				_, err := db.Exec(
					"INSERT INTO album_reviews (album_id, review_type) VALUES (?, ?)",
					msg.AlbumID, msg.ReviewType,
				)
				if err != nil {
					log.Printf("[Worker %d] DB insert failed, requeuing: %v", workerID, err)
					time.Sleep(50 * time.Millisecond)
					_ = d.Nack(false, true)
					continue
				}

				incrementReviewCount(msg.AlbumID, msg.ReviewType)

				_ = d.Ack(false)
			}
		}(i, msgs)
	}
	log.Printf("Started %d RabbitMQ consumer workers", workerCount)
	return nil
}
