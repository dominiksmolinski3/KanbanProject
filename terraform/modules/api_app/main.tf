locals {
  app_port = 8080

  cpu_cores  = 1
  memory_gib = 2

  ghcr_credentials_configured = var.ghcr_token != ""
  delivery_reports_configured = var.mail_delivery_report_key != ""
  captcha_secret_configured   = var.captcha_secret != ""
  vapid_private_configured    = var.push_vapid_private_key != ""
  fcm_credentials_configured  = var.push_fcm_credentials != ""

  app_name = "kanban-api-${var.env}"

  browser_origin = "https://${var.web_app_name}.${var.container_app_env_default_domain}"

  image = "ghcr.io/${var.github_repository_owner}/kanbanproject-app:${var.app_image_tag}"

  # sslfactory is required: pgjdbc's default reads ~/.postgresql/root.crt and never falls back to the JDK trust store.
  jdbc_url = "jdbc:postgresql://${var.postgres_fqdn}:5432/${var.postgres_database}?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory&authenticationPluginClassName=pl.myproject.kanbanproject2.config.EntraTokenAuthenticationPlugin&azureClientId="

  cors_allowed_origins = join(",", concat([local.browser_origin], var.extra_cors_origins))
}

resource "azurerm_container_app" "main" {
  tags                         = var.tags
  name                         = local.app_name
  resource_group_name          = var.resource_group_name
  container_app_environment_id = var.container_app_env_id
  workload_profile_name        = "Consumption"
  revision_mode                = "Single"
  depends_on = [
    terraform_data.migrate,
    azurerm_managed_redis_access_policy_assignment.main,
    time_sleep.wait_for_secrets_user,
    time_sleep.wait_for_blob_contributor,
    azurerm_key_vault_secret.jwt_secret,
    azurerm_key_vault_secret.messaging_pin_key,
    azurerm_key_vault_secret.messaging_log_key,
    azurerm_key_vault_secret.acs_email_connection_string,
    azurerm_key_vault_secret.mail_delivery_report_key,
    azurerm_key_vault_secret.captcha_secret,
    azurerm_key_vault_secret.vapid_private_key,
    azurerm_key_vault_secret.fcm_credentials,
    azurerm_key_vault_secret.ghcr_token,
  ]

  secret {
    name                = "jwt-secret-key"
    key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "JWT-SECRET-KEY")
    identity            = azurerm_user_assigned_identity.main.id
  }
  secret {
    name                = "messaging-pin-key"
    key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "MESSAGING-PIN-KEY")
    identity            = azurerm_user_assigned_identity.main.id
  }
  secret {
    name                = "messaging-log-key"
    key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "MESSAGING-LOG-KEY")
    identity            = azurerm_user_assigned_identity.main.id
  }
  dynamic "secret" {
    for_each = var.acs_mail_configured ? [1] : []
    content {
      name                = "acs-email-connection-string"
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "ACS-EMAIL-CONNECTION-STRING")
      identity            = azurerm_user_assigned_identity.main.id
    }
  }
  dynamic "secret" {
    for_each = local.delivery_reports_configured ? [1] : []
    content {
      name                = "app-mail-delivery-report-key"
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "APP-MAIL-DELIVERY-REPORT-KEY")
      identity            = azurerm_user_assigned_identity.main.id
    }
  }
  dynamic "secret" {
    for_each = local.vapid_private_configured ? [1] : []
    content {
      name                = "vapid-private-key"
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "VAPID-PRIVATE-KEY")
      identity            = azurerm_user_assigned_identity.main.id
    }
  }
  dynamic "secret" {
    for_each = local.fcm_credentials_configured ? [1] : []
    content {
      name                = "fcm-credentials"
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "FCM-CREDENTIALS")
      identity            = azurerm_user_assigned_identity.main.id
    }
  }
  dynamic "secret" {
    for_each = local.captcha_secret_configured ? [1] : []
    content {
      name                = "captcha-secret"
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "CAPTCHA-SECRET")
      identity            = azurerm_user_assigned_identity.main.id
    }
  }

  dynamic "secret" {
    for_each = local.ghcr_credentials_configured ? [1] : []

    content {
      name                = "ghcr-token"
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "GHCR-TOKEN")
      identity            = azurerm_user_assigned_identity.main.id
    }
  }

  secret {
    name  = "app-insights-connection-string"
    value = var.app_insights_connection_string
  }

  dynamic "secret" {
    for_each = var.otlp_export_enabled ? {
      "monitoring-push-password" = var.otlp_password_secret_name
      "monitoring-ca-cert"       = var.otlp_ca_secret_name
    } : {}
    content {
      name                = secret.key
      key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), secret.value)
      identity            = azurerm_user_assigned_identity.main.id
    }
  }

  secret {
    name                = "rabbitmq-password"
    key_vault_secret_id = format("%s/secrets/%s", trimsuffix(var.key_vault_uri, "/"), "RABBITMQ-PASSWORD")
    identity            = azurerm_user_assigned_identity.main.id
  }

  dynamic "registry" {
    for_each = local.ghcr_credentials_configured ? [1] : []

    content {
      server               = "ghcr.io"
      username             = var.ghcr_username
      password_secret_name = "ghcr-token"
    }
  }

  template {
    container {
      name   = "kanban-api"
      image  = local.image
      cpu    = local.cpu_cores
      memory = "${local.memory_gib}Gi"

      env {
        name  = "SPRING_DATASOURCE_URL"
        value = "${local.jdbc_url}${azurerm_user_assigned_identity.main.client_id}"
      }
      env {
        name  = "SPRING_DATASOURCE_USERNAME"
        value = azurerm_user_assigned_identity.main.name
      }
      env {
        name  = "DB_MIGRATE_ON_STARTUP"
        value = "false"
      }
      env {
        name        = "JWT_SECRET_KEY"
        secret_name = "jwt-secret-key"
      }
      dynamic "env" {
        for_each = var.acs_mail_configured ? [1] : []
        content {
          name        = "ACS_EMAIL_CONNECTION_STRING"
          secret_name = "acs-email-connection-string"
        }
      }
      env {
        name  = "ACS_EMAIL_SENDER_ADDRESS"
        value = var.acs_email_sender_address
      }
      dynamic "env" {
        for_each = local.delivery_reports_configured ? [1] : []
        content {
          name        = "APP_MAIL_DELIVERY_REPORT_KEY"
          secret_name = "app-mail-delivery-report-key"
        }
      }
      env {
        name  = "CAPTCHA_ENABLED"
        value = tostring(var.captcha_enabled)
      }
      env {
        name  = "MESSAGING_ENABLED"
        value = tostring(var.messaging_enabled)
      }
      env {
        name        = "MESSAGING_PIN_KEY"
        secret_name = "messaging-pin-key"
      }
      env {
        name        = "MESSAGING_LOG_KEY"
        secret_name = "messaging-log-key"
      }
      env {
        name  = "VAPID_PUBLIC_KEY"
        value = var.push_vapid_public_key
      }
      env {
        name  = "VAPID_SUBJECT"
        value = var.push_vapid_subject
      }
      dynamic "env" {
        for_each = local.vapid_private_configured ? [1] : []
        content {
          name        = "VAPID_PRIVATE_KEY"
          secret_name = "vapid-private-key"
        }
      }
      dynamic "env" {
        for_each = local.fcm_credentials_configured ? [1] : []
        content {
          name        = "FCM_CREDENTIALS"
          secret_name = "fcm-credentials"
        }
      }
      dynamic "env" {
        for_each = local.captcha_secret_configured ? [1] : []
        content {
          name        = "CAPTCHA_SECRET"
          secret_name = "captcha-secret"
        }
      }
      env {
        name  = "SECURITY_RATE_LIMIT_TRUSTED_PROXY_COUNT"
        value = tostring(var.ingress_trusted_proxy_count)
      }
      env {
        name  = "SECURITY_RATE_LIMIT_REDIS_HOST"
        value = var.redis_hostname
      }
      env {
        name  = "SECURITY_RATE_LIMIT_REDIS_PORT"
        value = tostring(var.redis_port)
      }
      env {
        name  = "SECURITY_RATE_LIMIT_REDIS_SSL"
        value = "true"
      }
      env {
        name  = "SECURITY_RATE_LIMIT_REDIS_ENTRA_CLIENT_ID"
        value = azurerm_user_assigned_identity.main.client_id
      }
      env {
        name  = "SECURITY_RATE_LIMIT_REDIS_USERNAME"
        value = azurerm_user_assigned_identity.main.principal_id
      }
      env {
        name  = "SECURITY_CORS_ALLOWED_ORIGINS"
        value = local.cors_allowed_origins
      }
      env {
        name  = "AZURE_STORAGE_BLOB_ENDPOINT"
        value = var.storage_blob_endpoint
      }
      env {
        name  = "AZURE_STORAGE_CONTAINER"
        value = var.storage_container_name
      }
      env {
        name  = "AZURE_STORAGE_IDENTITY_CLIENT_ID"
        value = azurerm_user_assigned_identity.main.client_id
      }
      env {
        name  = "ATTACHMENT_REPLICA_COUNT_HINT"
        value = tostring(var.max_replicas)
      }
      env {
        name  = "STOMP_RELAY_HOST"
        value = var.broker_app_name
      }
      env {
        name  = "STOMP_RELAY_PORT"
        value = tostring(var.broker_port)
      }
      env {
        name  = "STOMP_RELAY_USERNAME"
        value = var.broker_username
      }
      env {
        name        = "STOMP_RELAY_PASSWORD"
        secret_name = "rabbitmq-password"
      }
      env {
        name  = "LOG_FORMAT"
        value = "ecs"
      }

      env {
        name  = "DB_MAX_POOL_SIZE"
        value = tostring(max(1, floor(var.db_connection_budget / var.max_replicas)))
      }

      env {
        name  = "WARM_UP_DURATION"
        value = "20s"
      }

      env {
        name        = "APPLICATIONINSIGHTS_CONNECTION_STRING"
        secret_name = "app-insights-connection-string"
      }

      env {
        name  = "OTLP_METRICS_ENABLED"
        value = tostring(var.otlp_export_enabled)
      }
      env {
        name  = "OTLP_METRICS_URL"
        value = var.otlp_metrics_url
      }
      dynamic "env" {
        for_each = var.otlp_export_enabled ? {
          OTLP_METRICS_PASSWORD = "monitoring-push-password"
          OTLP_METRICS_CA_PEM   = "monitoring-ca-cert"
        } : {}
        content {
          name        = env.key
          secret_name = env.value
        }
      }

      env {
        name  = "APPLICATIONINSIGHTS_AUTHENTICATION_STRING"
        value = "Authorization=AAD;ClientId=${azurerm_user_assigned_identity.main.client_id}"
      }

      startup_probe {
        transport               = "HTTP"
        port                    = local.app_port
        path                    = "/actuator/health/readiness"
        interval_seconds        = 10
        timeout                 = 5
        failure_count_threshold = 30
      }

      readiness_probe {
        transport               = "HTTP"
        port                    = local.app_port
        path                    = "/actuator/health/readiness"
        interval_seconds        = 10
        timeout                 = 5
        failure_count_threshold = 3
        success_count_threshold = 1
      }

      liveness_probe {
        transport               = "HTTP"
        port                    = local.app_port
        path                    = "/actuator/health/liveness"
        interval_seconds        = 30
        timeout                 = 5
        failure_count_threshold = 3
      }
    }

    min_replicas = 1
    max_replicas = var.max_replicas

    http_scale_rule {
      name                = "http-scale"
      concurrent_requests = "10"
    }

  }


  ingress {
    external_enabled = false
    target_port      = local.app_port
    transport        = "http"

    traffic_weight {
      percentage      = 100
      latest_revision = true
    }
  }

  identity {
    type         = "UserAssigned"
    identity_ids = [azurerm_user_assigned_identity.main.id]
  }
}

resource "azurerm_user_assigned_identity" "migrator" {
  tags                = var.tags
  name                = "kanban-migrator-identity-${var.env}"
  location            = var.location
  resource_group_name = var.resource_group_name
}

resource "azurerm_container_app_job" "migrate" {
  tags                         = var.tags
  name                         = "kanban-api-migrate-${var.env}"
  resource_group_name          = var.resource_group_name
  location                     = var.location
  container_app_environment_id = var.container_app_env_id
  workload_profile_name        = "Consumption"

  replica_timeout_in_seconds = 900
  replica_retry_limit        = 0

  manual_trigger_config {
    parallelism              = 1
    replica_completion_count = 1
  }

  identity {
    type         = "UserAssigned"
    identity_ids = [azurerm_user_assigned_identity.migrator.id]
  }

  template {
    container {
      name    = "migrate"
      image   = local.image
      cpu     = 0.5
      memory  = "1Gi"
      command = ["java", "-XX:MaxRAMPercentage=60.0", "-jar", "/app/app.jar", "--migrate-only"]

      env {
        name  = "SPRING_DATASOURCE_URL"
        value = "${local.jdbc_url}${azurerm_user_assigned_identity.migrator.client_id}"
      }
      env {
        name  = "SPRING_DATASOURCE_USERNAME"
        value = azurerm_user_assigned_identity.migrator.name
      }
      env {
        # Without it a new table is owned by this identity rather than kanban_owner, and the next roles run cannot grant on it.
        name  = "DB_MIGRATION_INIT_SQL"
        value = "SET ROLE kanban_owner"
      }
      env {
        name  = "LOG_FORMAT"
        value = "ecs"
      }
    }
  }
}

resource "terraform_data" "migrate" {
  triggers_replace = [
    azurerm_container_app_job.migrate.id,
    var.app_image_tag,
    var.database_roles_ready,
  ]

  provisioner "local-exec" {
    interpreter = ["bash", "-c"]
    command     = replace(file("${path.root}/scripts/run-container-app-job.sh"), "\r", "")
    environment = {
      JOB            = azurerm_container_app_job.migrate.name
      RESOURCE_GROUP = var.resource_group_name
    }
  }
}

resource "azurerm_user_assigned_identity" "main" {
  tags                = var.tags
  name                = "kanban-app-identity-${var.env}"
  location            = var.location
  resource_group_name = var.resource_group_name
}

resource "azurerm_managed_redis_access_policy_assignment" "main" {
  managed_redis_id = var.redis_id
  object_id        = azurerm_user_assigned_identity.main.principal_id
}

resource "azurerm_role_assignment" "key_vault_secrets_user" {
  scope                = var.key_vault_id
  role_definition_name = "Key Vault Secrets User"
  principal_id         = azurerm_user_assigned_identity.main.principal_id
}

resource "time_sleep" "wait_for_secrets_user" {
  triggers = {
    role_assignment_id = azurerm_role_assignment.key_vault_secrets_user.id
  }
  create_duration = var.rbac_propagation_delay
}

resource "azurerm_role_assignment" "monitoring_metrics_publisher" {
  scope                = var.app_insights_id
  role_definition_name = "Monitoring Metrics Publisher"
  principal_id         = azurerm_user_assigned_identity.main.principal_id
}

resource "azurerm_role_assignment" "storage_blob_contributor" {
  scope                = var.storage_account_id
  role_definition_name = "Storage Blob Data Contributor"
  principal_id         = azurerm_user_assigned_identity.main.principal_id
}

resource "time_sleep" "wait_for_blob_contributor" {
  triggers = {
    role_assignment_id = azurerm_role_assignment.storage_blob_contributor.id
  }
  create_duration = var.rbac_propagation_delay
}

ephemeral "random_password" "jwt_secret_key" {
  length  = 64
  special = false
}

resource "azurerm_key_vault_secret" "jwt_secret" {
  tags             = var.tags
  name             = "JWT-SECRET-KEY"
  value_wo         = base64encode(ephemeral.random_password.jwt_secret_key.result)
  value_wo_version = var.jwt_secret_version
  content_type     = "base64 HMAC signing key"
  key_vault_id     = var.key_vault_id
}

ephemeral "random_password" "messaging_pin_key" {
  length  = 64
  special = false
}

resource "azurerm_key_vault_secret" "messaging_pin_key" {
  tags             = var.tags
  name             = "MESSAGING-PIN-KEY"
  value_wo         = ephemeral.random_password.messaging_pin_key.result
  value_wo_version = 1
  content_type     = "messaging PIN secret; replacing it invalidates every PIN"
  key_vault_id     = var.key_vault_id
}

ephemeral "random_password" "messaging_log_key" {
  length  = 64
  special = false
}

resource "azurerm_key_vault_secret" "messaging_log_key" {
  tags             = var.tags
  name             = "MESSAGING-LOG-KEY"
  value_wo         = ephemeral.random_password.messaging_log_key.result
  value_wo_version = 1
  content_type     = "messaging key log signing secret; replacing it publishes a new log key"
  key_vault_id     = var.key_vault_id
}

resource "azurerm_key_vault_secret" "acs_email_connection_string" {
  count = var.acs_mail_configured ? 1 : 0

  tags         = var.tags
  name         = "ACS-EMAIL-CONNECTION-STRING"
  value        = var.acs_email_connection_string
  content_type = "endpoint=...;accesskey=..."
  key_vault_id = var.key_vault_id
}

resource "azurerm_key_vault_secret" "mail_delivery_report_key" {
  count = local.delivery_reports_configured ? 1 : 0

  tags         = var.tags
  name         = "APP-MAIL-DELIVERY-REPORT-KEY"
  value        = var.mail_delivery_report_key
  content_type = "webhook shared key"
  key_vault_id = var.key_vault_id
}

resource "azurerm_key_vault_secret" "captcha_secret" {
  count = local.captcha_secret_configured ? 1 : 0

  tags         = var.tags
  name         = "CAPTCHA-SECRET"
  value        = var.captcha_secret
  content_type = "reCAPTCHA shared secret"
  key_vault_id = var.key_vault_id
}

resource "azurerm_key_vault_secret" "vapid_private_key" {
  count = local.vapid_private_configured ? 1 : 0

  tags         = var.tags
  name         = "VAPID-PRIVATE-KEY"
  value        = var.push_vapid_private_key
  content_type = "Web Push VAPID private key, base64url"
  key_vault_id = var.key_vault_id
}

resource "azurerm_key_vault_secret" "fcm_credentials" {
  count = local.fcm_credentials_configured ? 1 : 0

  tags         = var.tags
  name         = "FCM-CREDENTIALS"
  value        = var.push_fcm_credentials
  content_type = "Firebase service-account key (JSON)"
  key_vault_id = var.key_vault_id
}

resource "azurerm_key_vault_secret" "ghcr_token" {
  tags  = var.tags
  count = local.ghcr_credentials_configured ? 1 : 0

  name         = "GHCR-TOKEN"
  value        = var.ghcr_token
  content_type = "GitHub PAT, read:packages"
  key_vault_id = var.key_vault_id
}
