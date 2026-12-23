GRADLE ?= ./gradlew
ENV_FILE = deploy/compose/.env
COMPOSE = docker compose --env-file $(ENV_FILE) -f deploy/compose/compose.yaml

WEB_SOURCES = $(shell find web/src web/public -type f) web/index.html web/vite.config.ts

.PHONY: build test judge fmt up down attack bench e2e ci

web/node_modules: web/package-lock.json
	cd web && npm ci --no-audit --no-fund
	@touch $@

web/dist/index.html: web/node_modules $(WEB_SOURCES)
	cd web && npm run build

build: web/dist/index.html ## Build the front end, then compile and package every module
	$(GRADLE) bootJar :attacker:installDist

test: ## Unit and integration tests (needs Docker)
	$(GRADLE) test

judge: ## Prove the auditor: real core passes, broken core is caught
	$(GRADLE) :lab:test --rerun

fmt: web/node_modules ## Format the sources
	$(GRADLE) spotlessApply
	cd web && npm run fix

$(ENV_FILE):
	@umask 077 && { \
	  echo "POSTGRES_PASSWORD=$$(openssl rand -hex 24)"; \
	  echo "CORE_DB_PASSWORD=$$(openssl rand -hex 24)"; \
	  echo "AUDITOR_DB_PASSWORD=$$(openssl rand -hex 24)"; \
	  echo "DOUBLEBOOK_TOKEN_SECRET=$$(openssl rand -hex 32)"; \
	  echo "DOUBLEBOOK_ATTACK_KEY=$$(openssl rand -hex 24)"; \
	} > $@
	@echo "wrote random local secrets to $@"

up: build $(ENV_FILE) ## Start everything; the page is at http://localhost:18080
	$(COMPOSE) up -d --build --wait

down: $(ENV_FILE) ## Stop the stack and delete its data
	$(COMPOSE) down -v

e2e: web/node_modules ## Test the page in a browser, on a computer and a phone ("make up" first)
	cd web && npx playwright install chromium && npm run e2e

attack: $(ENV_FILE) ## Run every attack scenario against the local stack
	$(COMPOSE) run --rm --no-deps attacker all --target http://edge:18080

bench: ## Compare ways to claim a seat (BENCH_ARGS="--reps 1 --seconds 0.3" for a quick look)
	$(GRADLE) :bench:installDist
	bench/build/install/bench/bin/bench $(BENCH_ARGS)

ci: web/node_modules ## What the pipeline runs
	cd web && npm run check && npm test && npm run build
	$(GRADLE) spotlessCheck test
