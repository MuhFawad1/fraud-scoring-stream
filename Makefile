.DEFAULT_GOAL := help
JAVA_HOME ?= $(shell /usr/libexec/java_home -v 25 2>/dev/null)
export JAVA_HOME

help: ## Show targets
	@grep -E '^[a-zA-Z_-]+:.*?## ' $(MAKEFILE_LIST) | awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[36m%-8s\033[0m %s\n", $$1, $$2}'

test: ## Format check, compile with -Werror, unit and Kafka integration tests (needs Docker)
	mvn -B spotless:check verify

format: ## Apply google-java-format
	mvn -B spotless:apply

model: ## Retrain; rewrite the model, the parity fixture and the model card
	cd model && uv run python train.py

image: ## Build the jar and the container image
	mvn -B -DskipTests package
	docker build -t fraud-scoring-stream:local .

.PHONY: help test format model image
