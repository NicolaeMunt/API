data "aws_ecr_repository" "api" {
  name = "${var.project}-api" # created by infra/bootstrap
}

resource "aws_cloudwatch_log_group" "api" {
  name              = "/ecs/${var.project}-api"
  retention_in_days = var.log_retention_days
}

resource "aws_ecs_cluster" "main" {
  name = var.project
  setting {
    name  = "containerInsights"
    value = "disabled" # extra CloudWatch metrics cost money; logs are enough here
  }
}

resource "aws_ecs_cluster_capacity_providers" "main" {
  cluster_name       = aws_ecs_cluster.main.name
  capacity_providers = ["FARGATE", "FARGATE_SPOT"]
}

# ---- task definition ------------------------------------------------------

resource "aws_ecs_task_definition" "api" {
  family                   = "${var.project}-api"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.task_cpu
  memory                   = var.task_memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.task.arn

  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64" # Graviton, ~20% cheaper than x86
  }

  container_definitions = jsonencode([{
    name      = "api"
    image     = "${data.aws_ecr_repository.api.repository_url}:${var.image_tag}"
    essential = true
    portMappings = [{
      name          = "http"
      containerPort = 8080
      protocol      = "tcp"
    }]
    environment = [
      { name = "APP_DYNAMODB_TABLE", value = aws_dynamodb_table.games.name },
    ]
    # Bearer token for /mcp. The parameter is created by hand (infra/README.md),
    # so its value never lands in the Terraform state. ECS fails to start the
    # task if it does not exist.
    secrets = [
      { name = "MCP_TOKEN", valueFrom = local.mcp_token_parameter_arn },
    ]
    healthCheck = {
      command     = ["CMD-SHELL", "curl -fs http://localhost:8080/actuator/health/liveness || exit 1"]
      interval    = 15
      timeout     = 5
      retries     = 3
      startPeriod = 90 # Spring Boot on 0.25 vCPU starts slowly
    }
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        awslogs-group         = aws_cloudwatch_log_group.api.name
        awslogs-region        = var.region
        awslogs-stream-prefix = "api"
      }
    }
  }])
}

# ---- service discovery: how API Gateway finds the task -------------------

resource "aws_service_discovery_private_dns_namespace" "main" {
  name = "${var.project}.internal"
  vpc  = aws_vpc.main.id
}

resource "aws_service_discovery_service" "api" {
  name = "api"

  dns_config {
    namespace_id   = aws_service_discovery_private_dns_namespace.main.id
    routing_policy = "MULTIVALUE"
    dns_records {
      type = "SRV" # carries the port (8080); API Gateway would otherwise use 80
      ttl  = 10
    }
  }

  # No health_check_custom_config: an empty block is never stored by AWS, so
  # Terraform would plan to replace this service on every run. ECS registers
  # tasks once they run and deregisters them when they stop, and API Gateway
  # only routes to registered instances.
}

# ---- service ------------------------------------------------------------

resource "aws_ecs_service" "api" {
  name            = "${var.project}-api"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.api.arn
  desired_count   = 1

  capacity_provider_strategy {
    capacity_provider = var.use_fargate_spot ? "FARGATE_SPOT" : "FARGATE"
    weight            = 1
  }

  network_configuration {
    subnets          = aws_subnet.public[*].id
    security_groups  = [aws_security_group.api.id]
    assign_public_ip = true # pulls from ECR without a NAT gateway
  }

  service_registries {
    registry_arn   = aws_service_discovery_service.api.arn
    container_name = "api"
    container_port = 8080
  }

  # rolling update: start the new task, wait until healthy, then stop the old one
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }

  lifecycle {
    # After the first deploy, CI registers new task definitions and the
    # schedule changes the task count; Terraform must not undo either.
    ignore_changes = [task_definition, desired_count]
  }

  depends_on = [aws_ecs_cluster_capacity_providers.main]
}

# ---- scheduled scaling: 1 task during the day, 0 at night ----------------

locals {
  scheduled = var.schedule_start_cron != null && var.schedule_stop_cron != null
}

resource "aws_appautoscaling_target" "api" {
  service_namespace  = "ecs"
  resource_id        = "service/${aws_ecs_cluster.main.name}/${aws_ecs_service.api.name}"
  scalable_dimension = "ecs:service:DesiredCount"
  min_capacity       = 0
  max_capacity       = 1
}

resource "aws_appautoscaling_scheduled_action" "start" {
  count              = local.scheduled ? 1 : 0
  name               = "${var.project}-api-start"
  service_namespace  = aws_appautoscaling_target.api.service_namespace
  resource_id        = aws_appautoscaling_target.api.resource_id
  scalable_dimension = aws_appautoscaling_target.api.scalable_dimension
  schedule           = var.schedule_start_cron
  timezone           = var.schedule_timezone
  scalable_target_action {
    min_capacity = 1
    max_capacity = 1
  }
}

resource "aws_appautoscaling_scheduled_action" "stop" {
  count              = local.scheduled ? 1 : 0
  name               = "${var.project}-api-stop"
  service_namespace  = aws_appautoscaling_target.api.service_namespace
  resource_id        = aws_appautoscaling_target.api.resource_id
  scalable_dimension = aws_appautoscaling_target.api.scalable_dimension
  schedule           = var.schedule_stop_cron
  timezone           = var.schedule_timezone
  scalable_target_action {
    min_capacity = 0
    max_capacity = 0
  }
}
