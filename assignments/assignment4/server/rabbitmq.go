package main

import (
	"context"
	"encoding/json"
	"fmt"
	"time"

	amqp "github.com/rabbitmq/amqp091-go"
)

const QueueName = "album_reviews_queue"

type ReviewMessage struct {
	AlbumID    string `json:"albumId"`
	ReviewType string `json:"reviewType"` // "like" or "dislike"
}

type ChannelPool struct {
	conn     *amqp.Connection
	channels chan *amqp.Channel
}

func NewChannelPool(amqpURL string, poolSize int) (*ChannelPool, error) {
	conn, err := amqp.Dial(amqpURL)
	if err != nil {
		return nil, fmt.Errorf("failed to connect to RabbitMQ: %w", err)
	}

	pool := &ChannelPool{
		conn:     conn,
		channels: make(chan *amqp.Channel, poolSize),
	}

	for i := 0; i < poolSize; i++ {
		ch, err := conn.Channel()
		if err != nil {
			return nil, fmt.Errorf("failed to open channel: %w", err)
		}
		// 声明持久化队列（兼容 RabbitMQ 4.x）
		_, err = ch.QueueDeclare(
			QueueName,
			true,  // durable
			false, // autoDelete
			false, // exclusive
			false, // noWait
			nil,
		)
		if err != nil {
			return nil, fmt.Errorf("failed to declare queue: %w", err)
		}
		pool.channels <- ch
	}

	return pool, nil
}

func (p *ChannelPool) PublishReview(ctx context.Context, msg ReviewMessage) error {
	body, err := json.Marshal(msg)
	if err != nil {
		return err
	}

	ch := <-p.channels
	defer func() { p.channels <- ch }()

	pubCtx, cancel := context.WithTimeout(ctx, 3*time.Second)
	defer cancel()

	return ch.PublishWithContext(
		pubCtx,
		"",        // default exchange
		QueueName, // routing key
		false,     // mandatory
		false,     // immediate
		amqp.Publishing{
			ContentType:  "application/json",
			DeliveryMode: amqp.Persistent,
			Body:         body,
		},
	)
}

func (p *ChannelPool) GetConnection() *amqp.Connection {
	return p.conn
}

func (p *ChannelPool) Close() {
	close(p.channels)
	for ch := range p.channels {
		_ = ch.Close()
	}
	if p.conn != nil {
		_ = p.conn.Close()
	}
}
