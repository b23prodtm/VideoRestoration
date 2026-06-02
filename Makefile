.PHONY: help build push up down logs clean test health

PROJECT_NAME := video-restoration
IMAGE_TAG := latest
REGISTRY := localhost

help:
	@echo "🎬 Video Restoration - Commandes disponibles"
	@echo ""
	@echo "Build & Déploiement:"
	@echo "  make build              - Build Docker image"
	@echo "  make up                 - Lancer services (docker-compose)"
	@echo "  make down               - Arrêter services"
	@echo "  make rebuild            - Rebuild + restart"
	@echo ""
	@echo "Logs & Debug:"
	@echo "  make logs               - Afficher logs Tomcat"
	@echo "  make logs-worker        - Afficher logs worker Python"
	@echo "  make logs-all           - Tous logs (tail -f)"
	@echo "  make health             - Vérifier santé services"
	@echo ""
	@echo "Maintenance:"
	@echo "  make clean              - Nettoyer volumes/cache"
	@echo "  make reset              - Reset complet (WARNING: perte données)"
	@echo "  make db-shell           - Connecter PostgreSQL"
	@echo "  make redis-cli          - Redis CLI"
	@echo ""
	@echo "Test:"
	@echo "  make test-upload        - Test upload vidéo"
	@echo "  make test-status        - Test status API"

# ============================================
# BUILD
# ============================================

build:
	@echo "🔨 Building Docker image..."
	@mkdir -p data/{input,output,cache,postgres,redis} logs/{tomcat,worker}
	@docker-compose build --no-cache
	@echo "✅ Build complété"

build-dev:
	@echo "🔨 Building (cache enabled)..."
	@docker-compose build
	@echo "✅ Build complété"

# ============================================
# LIFECYCLE
# ============================================

up:
	@echo "🚀 Lancement services..."
	@docker-compose up -d
	@echo "⏳ Attente initialisation (30s)..."
	@sleep 30
	@make health

down:
	@echo "🛑 Arrêt services..."
	@docker-compose down
	@echo "✅ Services arrêtés"

restart:
	@make down
	@make up

rebuild:
	@make clean
	@make build
	@make up

ps:
	@docker-compose ps

# ============================================
# LOGS
# ============================================

logs:
	@docker-compose logs -f tomcat

logs-worker:
	@docker-compose logs -f tomcat | grep "Worker\|FastAPI"

logs-db:
	@docker-compose logs -f postgres

logs-redis:
	@docker-compose logs -f redis

logs-all:
	@docker-compose logs -f

# ============================================
# HEALTH & MONITORING
# ============================================

health:
	@echo "🏥 Vérification santé services..."
	@echo ""
	
	@echo "📡 Tomcat REST API:"
	@curl -s http://localhost:8080/health | jq . || echo "❌ DOWN"
	@echo ""
	
	@echo "🎬 Worker Python:"
	@curl -s http://localhost:8888/health | jq . || echo "❌ DOWN"
	@echo ""
	
	@echo "🗄️ PostgreSQL:"
	@docker-compose exec -T postgres pg_isready -U restoration >/dev/null 2>&1 && echo "✅ UP" || echo "❌ DOWN"
	@echo ""
	
	@echo "🔴 Redis:"
	@docker-compose exec -T redis redis-cli ping >/dev/null 2>&1 && echo "✅ UP" || echo "❌ DOWN"
	@echo ""

# ============================================
# DATABASE
# ============================================

db-shell:
	@echo "📊 PostgreSQL shell..."
	@docker-compose exec postgres psql -U restoration -d restoration

db-backup:
	@echo "💾 Backup PostgreSQL..."
	@mkdir -p backups
	@docker-compose exec -T postgres pg_dump -U restoration restoration \
		> backups/restoration_$(shell date +%Y%m%d_%H%M%S).sql
	@echo "✅ Backup complété"

db-restore:
	@echo "⚠️  Restauration DB (destructif!)"
	@read -p "Fichier backup: " BACKUP; \
	docker-compose exec -T postgres psql -U restoration restoration < $$BACKUP
	@echo "✅ Restauration complétée"

# ============================================
# REDIS
# ============================================

redis-cli:
	@docker-compose exec redis redis-cli

redis-monitor:
	@docker-compose exec redis redis-cli MONITOR

redis-keys:
	@docker-compose exec redis redis-cli KEYS "job:*" | head -20

# ============================================
# CLEANING
# ============================================

clean:
	@echo "🧹 Nettoyage..."
	@docker-compose down -v
	@rm -rf data/cache/*
	@echo "✅ Nettoyage complété"

reset:
	@echo "⚠️  RESET COMPLET (perte de données!)"
	@read -p "Confirmer [y/N]: " CONFIRM; \
	if [ "$$CONFIRM" = "y" ]; then \
		docker-compose down -v; \
		rm -rf data/* logs/*; \
		echo "✅ Reset complété"; \
	else \
		echo "Annulé"; \
	fi

# ============================================
# TESTING
# ============================================

test-health:
	@echo "🏥 Test health endpoints..."
	@curl -s http://localhost:8080/health | jq .
	@curl -s http://localhost:8888/health | jq .

test-upload:
	@echo "📤 Test upload vidéo..."
	@if [ ! -f test_video.mp4 ]; then \
		echo "❌ test_video.mp4 non trouvé"; \
		echo "Créer vidéo test: ffmpeg -f lavfi -i testsrc=size=640x480:duration=5 -f lavfi -i sine=f=1000:d=5 test_video.mp4"; \
		exit 1; \
	fi
	@curl -X POST \
		-F "file=@test_video.mp4" \
		http://localhost:8080/api/restore/upload \
		| jq .

test-status:
	@echo "📊 Test status (remplacer JOB_ID)..."
	@curl -s http://localhost:8080/api/restore/status/JOB_ID | jq .

test-list-jobs:
	@echo "📋 Lister jobs..."
	@curl -s http://localhost:8080/api/restore/jobs?limit=5 | jq .

# ============================================
# DEPLOYMENT
# ============================================

push:
	@echo "📦 Push Docker image..."
	@docker tag $(PROJECT_NAME):$(IMAGE_TAG) $(REGISTRY)/$(PROJECT_NAME):$(IMAGE_TAG)
	@docker push $(REGISTRY)/$(PROJECT_NAME):$(IMAGE_TAG)
	@echo "✅ Push complété"

# ============================================
# UTILS
# ============================================

version:
	@echo "$(PROJECT_NAME) v$(IMAGE_TAG)"
	@docker-compose version

info:
	@echo "🔍 Informations système..."
	@echo "Docker: $$(docker --version)"
	@echo "Docker-Compose: $$(docker-compose --version)"
	@echo "Espace disque: $$(df -h . | tail -1)"
	@echo ""
	@make ps