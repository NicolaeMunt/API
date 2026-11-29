#!/usr/bin/env bash
# Build the API image for ARM64, push it to ECR and roll it out on ECS.
#
#   deploy/aws-deploy.sh           # tag = current git commit
#   deploy/aws-deploy.sh <tag>     # redeploy an image already in ECR (rollback)
#
# Used both locally and by the CI deploy job. Needs the aws CLI with
# credentials, docker and python3. No Terraform state is needed: the names
# below are fixed by infra/ and can be overridden with env vars.
# Terraform never changes the running image; this script does.
set -euo pipefail
cd "$(dirname "$0")/.."

REGION=${AWS_REGION:-${AWS_DEFAULT_REGION:-$(aws configure get region 2>/dev/null || true)}}
REGION=${REGION:-eu-north-1}
CLUSTER=${ECS_CLUSTER:-gamevault}
SERVICE=${ECS_SERVICE:-gamevault-api}
FAMILY=${TASK_FAMILY:-gamevault-api}
REPO_NAME=${ECR_REPOSITORY_NAME:-gamevault-api}
# Built from the account id rather than stored anywhere; needs no IAM permission.
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
REGISTRY="$ACCOUNT.dkr.ecr.$REGION.amazonaws.com"
REPO="$REGISTRY/$REPO_NAME"

if [[ $# -ge 1 ]]; then
  TAG=$1
else
  TAG=$(git rev-parse --short=12 HEAD)
  # tags are immutable in ECR, so local changes get their own tag
  if ! git diff --quiet HEAD; then TAG="$TAG-dirty-$(date +%Y%m%d%H%M%S)"; fi
fi
IMAGE="$REPO:$TAG"
echo "== deploying $IMAGE to $CLUSTER/$SERVICE ($REGION)"

# Tell the CI job (if any) whether a task is running the new version.
report() { [[ -n "${GITHUB_OUTPUT:-}" ]] && echo "$1" >> "$GITHUB_OUTPUT"; return 0; }

# ECR login tokens are too long for some credential stores (e.g. Windows
# Credential Manager via Docker Desktop: "The stub received bad data"), so
# log in with a throwaway Docker config that is deleted on exit.
DOCKER_CONFIG=$(mktemp -d)
export DOCKER_CONFIG
trap 'rm -rf "$DOCKER_CONFIG"' EXIT
echo '{}' > "$DOCKER_CONFIG/config.json"
aws ecr get-login-password --region "$REGION" \
  | docker login --username AWS --password-stdin "$REGISTRY" >/dev/null 2>&1

if aws ecr describe-images --region "$REGION" --repository-name "$REPO_NAME" \
     --image-ids "imageTag=$TAG" >/dev/null 2>&1; then
  echo "== image already in ECR, not rebuilding"
elif [[ $# -ge 1 ]]; then
  echo "error: $IMAGE is not in ECR" >&2
  exit 1
else
  echo "== building linux/arm64 image"
  # --provenance=false: one plain image per tag, instead of an index plus
  # untagged attestation entries that would count against the ECR "keep 10" rule
  docker buildx build --platform linux/arm64 --provenance=false -t "$IMAGE" --push .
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
  report "running=false"
  exit 0
fi

# Wait for ECS's own verdict on the rollout. "aws ecs wait services-stable"
# isn't enough: it returns as soon as the old task is gone, while ECS keeps
# the deployment IN_PROGRESS for another minute or two before marking it
# COMPLETED, and it also returns "stable" after a circuit-breaker rollback.
echo "== waiting for ECS to finish the rollout"
for _ in $(seq 1 60); do  # up to 15 minutes
  # shellcheck disable=SC2016 # the backticks are JMESPath literals, not shell
  read -r PRIMARY_TD ROLLOUT < <(aws ecs describe-services --region "$REGION" \
    --cluster "$CLUSTER" --services "$SERVICE" --output text \
    --query 'services[0].deployments[?status==`PRIMARY`] | [0].[taskDefinition, rolloutState]')
  if [[ "$PRIMARY_TD" != "$NEW_ARN" ]]; then
    echo "error: ECS rolled back $TAG to $PRIMARY_TD (the new task never became healthy)." >&2
    echo "       See the service events and the /ecs/$SERVICE logs." >&2
    exit 1
  fi
  case "$ROLLOUT" in
    COMPLETED)
      report "running=true"
      echo "== deployed $TAG"
      exit 0 ;;
    FAILED)
      echo "error: rollout of $TAG failed; see the service events and the /ecs/$SERVICE logs." >&2
      exit 1 ;;
  esac
  sleep 15
done
echo "error: rollout of $TAG still $ROLLOUT after 15 minutes." >&2
exit 1
