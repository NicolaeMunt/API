# Public entry point. Replaces nginx: routing, throttling and access logs.
# HTTP API -> VPC Link -> Cloud Map (SRV) -> the Fargate task on 8080.
# /actuator is deliberately not routed; ECS checks health inside the task.

resource "aws_apigatewayv2_api" "main" {
  name          = var.project
  protocol_type = "HTTP"
}

resource "aws_apigatewayv2_vpc_link" "main" {
  name               = var.project
  subnet_ids         = aws_subnet.public[*].id
  security_group_ids = [aws_security_group.vpc_link.id]
}

resource "aws_apigatewayv2_integration" "api" {
  api_id               = aws_apigatewayv2_api.main.id
  integration_type     = "HTTP_PROXY"
  integration_method   = "ANY"
  connection_type      = "VPC_LINK"
  connection_id        = aws_apigatewayv2_vpc_link.main.id
  integration_uri      = aws_service_discovery_service.api.arn
  timeout_milliseconds = 15000 # same as nginx proxy_read_timeout
}

resource "aws_apigatewayv2_route" "routes" {
  for_each = toset([
    "ANY /api/{proxy+}",
    "GET /",            # the web UI (src/main/resources/static/index.html)
    "GET /whoami",
    "POST /mcp", # MCP requests; the app checks the bearer token
    "GET /mcp",  # clients probe for an SSE stream; the app answers 405 (none), not a gateway 404
  ])
  api_id    = aws_apigatewayv2_api.main.id
  route_key = each.value
  target    = "integrations/${aws_apigatewayv2_integration.api.id}"
}

resource "aws_cloudwatch_log_group" "api_gateway" {
  name              = "/apigateway/${var.project}"
  retention_in_days = var.log_retention_days
}

resource "aws_apigatewayv2_stage" "default" {
  api_id      = aws_apigatewayv2_api.main.id
  name        = "$default"
  auto_deploy = true

  default_route_settings {
    throttling_rate_limit  = var.api_rate_limit
    throttling_burst_limit = var.api_burst_limit
  }

  access_log_settings {
    destination_arn = aws_cloudwatch_log_group.api_gateway.arn
    format = jsonencode({
      requestId        = "$context.requestId"
      ip               = "$context.identity.sourceIp"
      method           = "$context.httpMethod"
      path             = "$context.path"
      status           = "$context.status"
      latencyMs        = "$context.responseLatency"
      integrationError = "$context.integrationErrorMessage"
    })
  }
}
