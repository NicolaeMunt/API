output "region" {
  value = var.region
}

output "api_url" {
  description = "Public base URL, e.g. <api_url>/api/games"
  value       = aws_apigatewayv2_stage.default.invoke_url
}

output "ecr_repository_url" {
  value = data.aws_ecr_repository.api.repository_url
}

output "dynamodb_table" {
  value = aws_dynamodb_table.games.name
}

output "ecs_cluster" {
  value = aws_ecs_cluster.main.name
}

output "ecs_service" {
  value = aws_ecs_service.api.name
}

output "task_definition_family" {
  value = aws_ecs_task_definition.api.family
}

output "github_deploy_role_arn" {
  description = "Set as the AWS_DEPLOY_ROLE_ARN repository variable in GitHub"
  value       = aws_iam_role.deploy.arn
}

output "api_log_group" {
  description = "aws logs tail <this> --follow"
  value       = aws_cloudwatch_log_group.api.name
}
