# Must match docs/dynamodb-design.md and DynamoDbTableInitializer.java.

resource "aws_dynamodb_table" "games" {
  name         = "${var.project}-games"
  billing_mode = "PAY_PER_REQUEST"
  hash_key     = "pk"

  attribute {
    name = "pk"
    type = "S"
  }
  attribute {
    name = "gsi_all"
    type = "S"
  }
  attribute {
    name = "gsi_genre"
    type = "S"
  }
  attribute {
    name = "gsi_sk"
    type = "S"
  }

  global_secondary_index {
    name            = "all-live"
    projection_type = "ALL"
    key_schema {
      attribute_name = "gsi_all"
      key_type       = "HASH"
    }
    key_schema {
      attribute_name = "gsi_sk"
      key_type       = "RANGE"
    }
  }

  global_secondary_index {
    name            = "by-genre"
    projection_type = "ALL"
    key_schema {
      attribute_name = "gsi_genre"
      key_type       = "HASH"
    }
    key_schema {
      attribute_name = "gsi_sk"
      key_type       = "RANGE"
    }
  }

  point_in_time_recovery {
    enabled = var.dynamodb_point_in_time_recovery
  }

  # Encryption at rest is always on. Without a server_side_encryption block
  # it uses an AWS-owned key, which is free (a KMS key would add charges).
}
