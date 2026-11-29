# One-time, account-level resources. Applied once with LOCAL state:
#
#   terraform -chdir=infra/bootstrap init
#   terraform -chdir=infra/bootstrap apply
#   terraform -chdir=infra/bootstrap output -raw backend_config > infra/backend.hcl
#
# They outlive the main stack on purpose: `terraform destroy` of infra/
# (to stop paying at the end of a session) keeps the state, the images and
# the GitHub trust in place.

terraform {
  required_version = ">= 1.10"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.70"
    }
  }
}

variable "region" {
  type    = string
  default = "eu-north-1"
}

variable "project" {
  type    = string
  default = "gamevault"
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { Project = var.project, Stack = "bootstrap", ManagedBy = "terraform" }
  }
}

data "aws_caller_identity" "current" {}

# ---- Terraform state for infra/ --------------------------------------------

resource "aws_s3_bucket" "state" {
  # bucket names are global, so the account id keeps it unique
  bucket = "${var.project}-tfstate-${data.aws_caller_identity.current.account_id}"
}

resource "aws_s3_bucket_versioning" "state" {
  bucket = aws_s3_bucket.state.id
  versioning_configuration {
    status = "Enabled" # lets you recover an older state if one gets corrupted
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "state" {
  bucket = aws_s3_bucket.state.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256"
    }
  }
}

resource "aws_s3_bucket_public_access_block" "state" {
  bucket                  = aws_s3_bucket.state.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# ---- container images ---------------------------------------------------

resource "aws_ecr_repository" "api" {
  name                 = "${var.project}-api"
  image_tag_mutability = "IMMUTABLE" # a tag (git sha) always means the same image
  force_delete         = true

  image_scanning_configuration {
    scan_on_push = true
  }
}

resource "aws_ecr_lifecycle_policy" "api" {
  repository = aws_ecr_repository.api.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "keep the last 10 images"
      selection = {
        tagStatus   = "any"
        countType   = "imageCountMoreThan"
        countNumber = 10
      }
      action = { type = "expire" }
    }]
  })
}

# ---- GitHub Actions -> AWS without stored keys (OIDC) ---------------------
# One per account. The role that trusts it is in infra/ (deploy role).

resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
}

# ---- outputs ------------------------------------------------------------

output "state_bucket" {
  value = aws_s3_bucket.state.bucket
}

output "ecr_repository_url" {
  value = aws_ecr_repository.api.repository_url
}

output "backend_config" {
  description = "Contents for infra/backend.hcl"
  value       = <<-EOT
    bucket       = "${aws_s3_bucket.state.bucket}"
    key          = "${var.project}/terraform.tfstate"
    region       = "${var.region}"
    use_lockfile = true
  EOT
}
