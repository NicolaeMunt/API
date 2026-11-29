#!/usr/bin/env bash
# Build the API image for ARM64, push it to ECR and roll it out on ECS.
#
#   deploy/aws-deploy.sh           # tag = current git commit
#   deploy/aws-deploy.sh <tag>     # redeploy an image already in ECR (rollback)
#
# Needs: aws CLI logged in, docker (buildx), python3, and an applied infra/
# stack (names and URLs are read from its Terraform outputs).
# The same steps run in CI; Terraform never changes the running image.
set -euo pipefail
cd "$(dirname "$0")/.."

tf_out() { terraform -chdir=infra output -raw "$1"; }
REGION=$(tf_out region)
REPO=$(tf_out ecr_repository_url)
CLUSTER=$(tf_out ecs_cluster)
SERVICE=$(tf_out ecs_service)
FAMILY=$(tf_out task_definition_family)

if [[ $# -ge 1 ]]; then
  TAG=$1
else
  TAG=$(git rev-parse --short=12 HEAD)
  # tags are immutable in ECR, so local changes get their own tag
  if ! git diff --quiet HEAD; then TAG="$TAG-dirty-$(date +%Y%m%d%H%M%S)"; fi
fi
IMAGE="$REPO:$TAG"
echo "== deploying $IMAGE to $CLUSTER/$SERVICE ($REGION)"

aws ecr get-login-password --region "$REGION" \
  | docker login --username AWS --password-stdin "${REPO%%/*}" >/dev/null

if aws ecr describe-images --region "$REGION" --repository-name "${REPO#*/}" \
     --image-ids "imageTag=$TAG" >/dev/null 2>&1; then
  echo "== image already in ECR, not rebuilding"
elif [[ $# -ge 1 ]]; then
  echo "error: $IMAGE is not in ECR" >&2
  exit 1
else
  echo "== building linux/arm64 image"
  docker buildx build --platform linux/arm64 -t "$IMAGE" --push .
fi

echo "== registering a task definition revision with the new image"
CURRENT=$(aws ecs describe-task-definition --region "$REGION" \
            --task-definition "$FAMILY" --query taskDefinition --output json)
NEW_DEF=$(IMAGE="$IMAGE" python3 -c '
import json, os, sys
td = json.load(sys.stdin)
for k in ("taskDefinitionArn", "revision", "status", "requiresAttributes",
          "compatibilities", "registeredAt", "registeredBy", "deregisteredAt"):
    td.pop(k, None)
for c in td["containerDefinitions"]:
    if c["name"] == "api":
        c["image"] = os.environ["IMAGE"]
print(json.dumps(td))
' <<<"$CURRENT")
NEW_ARN=$(aws ecs register-task-definition --region "$REGION" \
            --cli-input-json "$NEW_DEF" --query taskDefinition.taskDefinitionArn --output text)
echo "   $NEW_ARN"

echo "== rolling out (new task must pass its health check before the old one stops)"
aws ecs update-service --region "$REGION" --cluster "$CLUSTER" --service "$SERVICE" \
  --task-definition "$NEW_ARN" >/dev/null
DESIRED=$(aws ecs describe-services --region "$REGION" --cluster "$CLUSTER" --services "$SERVICE" \
            --query 'services[0].desiredCount' --output text)
if [[ "$DESIRED" == "0" ]]; then
  echo "== service is scaled to 0 (outside the schedule); the new version starts at the next scale-up"
  exit 0
fi
aws ecs wait services-stable --region "$REGION" --cluster "$CLUSTER" --services "$SERVICE"
echo "== deployed $TAG: $(tf_out api_url)"
