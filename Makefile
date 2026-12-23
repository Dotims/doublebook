GRADLE ?= ./gradlew
ENV_FILE = deploy/compose/.env
COMPOSE = docker compose --env-file $(ENV_FILE) -f deploy/compose/compose.yaml

.PHONY: build test judge fmt up down attack bench ci

build: ## Compile and package every module
	$(GRADLE) bootJar :attacker:installDist

test: ## Unit and integration tests (needs Docker)
	$(GRADLE) test

judge: ## Prove the auditor: real core passes, broken core is caught
	$(GRADLE) :lab:test --rerun

fmt: ## Format the sources
	$(GRADLE) spotlessApply

$(ENV_FILE):
	@umask 077 && { \
	  echo "POSTGRES_PASSWORD=$$(openssl rand -hex 24)"; \
	  echo "CORE_DB_PASSWORD=$$(openssl rand -hex 24)"; \
	  echo "AUDITOR_DB_PASSWORD=$$(openssl rand -hex 24)"; \
	  echo "DOUBLEBOOK_TOKEN_SECRET=$$(openssl rand -hex 32)"; \
	  echo "DOUBLEBOOK_ATTACK_KEY=$$(openssl rand -hex 24)"; \
	} > $@
	@echo "wrote random local secrets to $@"

up: build $(ENV_FILE) ## Start PostgreSQL, core and auditor
	$(COMPOSE) up -d --build --wait

down: $(ENV_FILE) ## Stop the stack and delete its data
	$(COMPOSE) down -v

attack: ## Run every attack scenario against the local stack
	attacker/build/install/attacker/bin/attacker all

bench: ## Compare ways to claim a seat (BENCH_ARGS="--reps 1 --seconds 0.3" for a quick look)
	$(GRADLE) :bench:installDist
	bench/build/install/bench/bin/bench $(BENCH_ARGS)

ci: ## What the pipeline runs
	$(GRADLE) spotlessCheck test
