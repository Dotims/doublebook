GRADLE ?= ./gradlew
ENV_FILE = deploy/compose/.env
COMPOSE = docker compose --env-file $(ENV_FILE) -f deploy/compose/compose.yaml
SECRETS = POSTGRES_PASSWORD CORE_DB_PASSWORD AUDITOR_DB_PASSWORD DOUBLEBOOK_TOKEN_SECRET \
  DOUBLEBOOK_ATTACK_KEY PAYMENTS_KEY PAYMENTS_AUDIT_KEY PAYMENTS_WEBHOOK_SECRET

WEB_SOURCES = $(shell find web/src web/public -type f) web/index.html web/vite.config.ts

.PHONY: build test judge faults fmt secrets up down logs attack bench e2e ci ci-page ci-services

web/node_modules: web/package-lock.json
	cd web && npm ci --no-audit --no-fund
	@touch $@

web/dist/index.html: web/node_modules $(WEB_SOURCES)
	cd web && npm run build

build: web/dist/index.html ## Build the front end, then compile and package every module
	$(GRADLE) bootJar :attacker:installDist :payment-sim:installDist

test: ## Unit and integration tests (needs Docker)
	$(GRADLE) test

judge: ## Prove the auditor: real core passes, broken core is caught
	$(GRADLE) :lab:test --rerun

faults: ## Break the core, its database, the broker and the network under a busy sale (about 6 minutes)
	$(GRADLE) :lab:faults --rerun

fmt: web/node_modules ## Format the sources
	$(GRADLE) spotlessApply
	cd web && npm run fix

secrets: ## Write random secrets for this computer. The ones that are there stay as they are
	@umask 077 && touch $(ENV_FILE) && for name in $(SECRETS); do \
	  grep -q "^$$name=" $(ENV_FILE) || echo "$$name=$$(openssl rand -hex 32)" >> $(ENV_FILE); \
	done

up: build secrets ## Start everything; the page is at http://localhost:18080
	$(COMPOSE) up -d --build --wait

down: secrets ## Stop the stack and delete its data
	$(COMPOSE) down -v

logs: secrets ## What every service has written so far
	$(COMPOSE) logs --no-color

e2e: web/node_modules ## Test the page in a browser, on a computer and a phone ("make up" first)
	cd web && PLAYWRIGHT_SKIP_BROWSER_GC=1 npx playwright install --only-shell chromium && npm run e2e

attack: secrets ## Run every attack scenario against the local stack
	$(COMPOSE) run --rm --no-deps attacker all --target http://edge:18080

bench: ## Compare ways to claim a seat (BENCH_ARGS="--reps 1 --seconds 0.3" for a quick look)
	$(GRADLE) :bench:installDist
	bench/build/install/bench/bin/bench $(BENCH_ARGS)

ci: ci-page ci-services judge ## What the pipeline runs before it starts the stack

ci-page: web/node_modules
	cd web && npm run check && npm test && npm run build

ci-services:
	$(GRADLE) spotlessCheck test -x :lab:test
