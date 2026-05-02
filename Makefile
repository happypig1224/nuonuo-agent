.PHONY: test-backend build-frontend test build up down

test-backend:
	cd nuonuo-server && mvn test

build-frontend:
	cd nuonuo-h5 && npm ci && npm run build

test: test-backend

build:
	cd nuonuo-server && mvn clean package -DskipTests
	cd nuonuo-h5 && npm ci && npm run build

up:
	docker compose -f deploy/docker-compose.yml up -d --build

down:
	docker compose -f deploy/docker-compose.yml down
