terraform {
  required_version = ">= 1.10"

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.70"
    }
  }

  # Bucket and region come from backend.hcl, written by infra/bootstrap:
  #   terraform -chdir=infra init -backend-config=backend.hcl
  # use_lockfile = native S3 state locking (Terraform >= 1.10), no DynamoDB lock table.
  backend "s3" {}
}

provider "aws" {
  region = var.region
  default_tags {
    tags = { Project = var.project, Stack = "main", ManagedBy = "terraform" }
  }
}

data "aws_caller_identity" "current" {}
data "aws_availability_zones" "available" {
  state = "available"
}
