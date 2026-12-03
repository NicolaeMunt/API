variable "region" {
  type    = string
  default = "eu-north-1"
}

variable "project" {
  type    = string
  default = "gamevault"
}

variable "image_tag" {
  description = "Tag of the API image in ECR to run (the git commit sha). After the first deploy, CI changes this through the ECS API, not Terraform."
  type        = string
}

variable "github_repository" {
  description = "owner/repo allowed to deploy through GitHub OIDC"
  type        = string
  default     = "NicolaeMunt/API"
}

variable "github_subject_repo" {
  description = <<-EOT
    The repository part of the OIDC "sub" claim GitHub sends. This repo uses
    GitHub's immutable subject format, owner@owner_id/repo@repo_id, so a
    rename or a re-created repo with the same name can't deploy. Look it up
    with: gh api repos/<owner>/<repo>/actions/oidc/customization/sub
    (sub_claim_prefix). For repos without immutable subjects, use "owner/repo".
  EOT
  type        = string
  default     = "NicolaeMunt@114097090/API@1460454115"
}

variable "github_deploy_branch" {
  type    = string
  default = "main"
}

variable "alert_email" {
  description = "Where AWS Budgets sends cost alerts. Set it in terraform.tfvars (not committed)."
  type        = string
}

variable "monthly_budget_usd" {
  description = "Alerts at 50%, 100% and a forecast over 100% of this"
  type        = number
  default     = 20
}

variable "task_cpu" {
  description = "Fargate CPU units (256 = 0.25 vCPU)"
  type        = number
  default     = 256
}

variable "task_memory" {
  description = "MiB; Spring Boot needs about 1 GB"
  type        = number
  default     = 1024
}

variable "use_fargate_spot" {
  description = "About 70% cheaper; AWS may stop the task with 2 minutes' notice and ECS starts a new one. Leave off while demoing."
  type        = bool
  default     = false
}

variable "schedule_timezone" {
  type    = string
  default = "Europe/Chisinau"
}

variable "schedule_start_cron" {
  description = "When the API is scaled to 1 task. Set both schedules to null to run 24/7."
  type        = string
  default     = "cron(0 9 * * ? *)"
  nullable    = true
}

variable "schedule_stop_cron" {
  description = "When the API is scaled to 0 tasks (stops the Fargate and IPv4 charges)"
  type        = string
  default     = "cron(0 23 * * ? *)"
  nullable    = true
}

variable "api_rate_limit" {
  description = "Steady requests/second across the API (nginx had 20r/s per client)"
  type        = number
  default     = 20
}

variable "api_burst_limit" {
  type    = number
  default = 40
}

variable "log_retention_days" {
  type    = number
  default = 7
}

variable "mcp_token_parameter" {
  description = "SSM Parameter Store name (SecureString) of the /mcp bearer token. Created by hand, see README."
  type        = string
  default     = "/gamevault/mcp-token"
}

variable "dynamodb_point_in_time_recovery" {
  description = "Continuous backups (small extra cost). Worth turning on once the data matters."
  type        = bool
  default     = false
}
