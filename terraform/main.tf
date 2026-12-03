locals {
  tags = merge(
    {
      environment = var.env
      application = "kanban"
      managed_by  = "terraform"
      owner       = var.owner_tag
      repository  = "github.com/${var.github_repository_owner}/KanbanProject"
    },
    var.extra_tags,
  )

  log_retention_days = {
    dev  = 30
    uat  = 30
    prod = 90
  }
}

data "azurerm_client_config" "current" {}

resource "azurerm_resource_group" "main" {
  tags     = local.tags
  name     = var.resource_group_name
  location = var.location

  lifecycle {
    prevent_destroy = true

    precondition {
      condition     = can(regex("(^|[^a-z])${var.env}([^a-z]|$)", var.resource_group_name))
      error_message = "resource_group_name (${var.resource_group_name}) does not name env (${var.env}); the -var-file and the backend key are probably from different environments."
    }

    precondition {
      condition     = var.env != "prod" || var.acs != null
      error_message = <<-EOT
        prod would deploy with mail switched off.

        Set acs for env = "prod".

        null means mail off: the app starts, signup answers 200, the
        verification code is stored, and the message is dropped. The
        revision is healthy and there is nothing in the log to look at.

        Name a resource group, a Communication Services resource and an
        email service in acs; Terraform creates them (or imports them, if
        they already exist) with an Azure-managed *.azurecomm.net domain,
        which needs no DNS.

        See terraform/README.md, section "Mail".
      EOT
    }
  }
}

resource "azurerm_log_analytics_workspace" "main" {
  tags                = local.tags
  name                = "law-kanban-${var.env}"
  location            = azurerm_resource_group.main.location
  resource_group_name = azurerm_resource_group.main.name
  sku                 = "PerGB2018"
  retention_in_days   = lookup(local.log_retention_days, var.env, 30)
}

resource "azurerm_application_insights" "main" {
  tags                         = local.tags
  name                         = "appi-kanban-${var.env}"
  location                     = azurerm_resource_group.main.location
  resource_group_name          = azurerm_resource_group.main.name
  workspace_id                 = azurerm_log_analytics_workspace.main.id
  application_type             = "java"
  local_authentication_enabled = false
}

module "vnet" {
  source                          = "./modules/vnet"
  resource_group_name             = azurerm_resource_group.main.name
  location                        = azurerm_resource_group.main.location
  env                             = var.env
  log_analytics_workspace_id      = azurerm_log_analytics_workspace.main.id
  ingress_source_address_prefixes = var.ingress_source_address_prefixes
  monitoring_nat_gateway_enabled  = var.monitoring_enabled && var.monitoring_nat_gateway_enabled
  tags                            = local.tags
}

module "key_vault" {
  source                      = "./modules/key_vault"
  resource_group_name         = azurerm_resource_group.main.name
  location                    = azurerm_resource_group.main.location
  env                         = var.env
  private_endpoint_subnet_id  = module.vnet.private_endpoint_subnet_id
  vnet_id                     = module.vnet.id
  ip_rules                    = concat(var.key_vault_allowed_ips, var.key_vault_runner_ips)
  allow_azure_services_bypass = var.key_vault_allow_azure_services_bypass
  network_default_action      = var.key_vault_network_default_action
  purge_protection_enabled    = var.key_vault_purge_protection_enabled
  soft_delete_retention_days  = var.key_vault_soft_delete_retention_days
  rbac_propagation_delay      = var.rbac_propagation_delay
  operator_object_id          = var.terraform_operator_object_id
  tags                        = local.tags
}

module "postgres" {
  source              = "./modules/postgres"
  resource_group_name = azurerm_resource_group.main.name
  location            = azurerm_resource_group.main.location
  env                 = var.env
  vnet_id             = module.vnet.id
  subnet_id           = module.vnet.db_subnet_id
  key_vault_id        = module.key_vault.id
  tenant_id           = data.azurerm_client_config.current.tenant_id

  sku_name                     = var.postgres_sku_name
  storage_mb                   = var.postgres_storage_mb
  zone                         = var.postgres_zone
  high_availability_mode       = var.postgres_high_availability_mode
  standby_availability_zone    = var.postgres_standby_availability_zone
  backup_retention_days        = var.postgres_backup_retention_days
  geo_redundant_backup_enabled = var.postgres_geo_redundant_backup_enabled
  password_auth_enabled        = var.postgres_password_auth_enabled
  tags                         = local.tags

  depends_on = [module.key_vault]
}

module "storage" {
  source                     = "./modules/storage"
  resource_group_name        = azurerm_resource_group.main.name
  location                   = azurerm_resource_group.main.location
  env                        = var.env
  replication_type           = var.storage_replication_type
  vnet_id                    = module.vnet.id
  private_endpoint_subnet_id = module.vnet.storage_subnet_id
  tags                       = local.tags

  retention_days = coalesce(var.attachment_retention_days, var.postgres_backup_retention_days)
}

module "backup" {
  source                     = "./modules/backup"
  env                        = var.env
  location                   = var.backup_location
  tags                       = local.tags
  job_resource_group_name    = azurerm_resource_group.main.name
  job_location               = azurerm_resource_group.main.location
  container_app_env_id       = module.vnet.container_app_env_id
  writer_subnet_id           = module.vnet.backend_subnet_id
  postgres_fqdn              = module.postgres.fqdn
  postgres_database          = module.postgres.postgres_db_name
  rbac_propagation_delay     = var.rbac_propagation_delay
  log_analytics_workspace_id = azurerm_log_analytics_workspace.main.id
  alerts_enabled             = var.alert_email != ""
  action_group_id            = module.diagnostics.action_group_id

  monitoring_subnet_id    = var.monitoring_enabled ? module.vnet.monitoring_subnet_id : null
  monitoring_principal_id = try(module.monitoring_vm[0].identity_principal_id, null)

  attachment_account_id     = module.storage.id
  attachment_container_name = module.storage.container_name
  attachment_retention_days = coalesce(var.attachment_retention_days, var.postgres_backup_retention_days)

  depends_on = [module.postgres]
}

resource "terraform_data" "backup_round_trip" {
  triggers_replace = [module.backup.jobs_revision]

  # After api_app, whose migrate job runs after db_roles: the dump logs in as kanban_reader and the drill reads flyway_schema_history.
  depends_on = [module.api_app]

  provisioner "local-exec" {
    interpreter = ["bash", "-c"]
    command     = replace(file("${path.root}/scripts/run-container-app-job.sh"), "\r", "")
    environment = {
      JOB            = module.backup.job_name
      RESOURCE_GROUP = azurerm_resource_group.main.name
    }
  }

  provisioner "local-exec" {
    interpreter = ["bash", "-c"]
    command     = replace(file("${path.root}/scripts/run-container-app-job.sh"), "\r", "")
    environment = {
      JOB            = module.backup.restore_drill_job_name
      RESOURCE_GROUP = azurerm_resource_group.main.name
    }
  }
}

module "db_roles" {
  source                 = "./modules/db_roles"
  env                    = var.env
  resource_group_name    = azurerm_resource_group.main.name
  location               = azurerm_resource_group.main.location
  tags                   = local.tags
  container_app_env_id   = module.vnet.container_app_env_id
  key_vault_id           = module.key_vault.id
  key_vault_uri          = module.key_vault.uri
  tenant_id              = module.postgres.tenant_id
  password_login_enabled = module.postgres.password_auth_enabled
  postgres_admin_login   = module.postgres.administrator_login
  postgres_server_name   = module.postgres.postgres_server_name
  postgres_fqdn          = module.postgres.fqdn
  postgres_database      = module.postgres.postgres_db_name
  owner                  = module.api_app.migrator_identity
  writer                 = module.api_app.identity
  reader                 = module.backup.identity
  rbac_propagation_delay = var.rbac_propagation_delay
}

module "mail" {
  source                     = "./modules/mail"
  count                      = var.acs == null ? 0 : 1
  resource_group_name        = var.acs.resource_group_name
  communication_service_name = var.acs.communication_service_name
  email_service_name         = var.acs.email_service_name
  tags                       = local.tags
}

module "redis" {
  source                     = "./modules/redis"
  resource_group_name        = azurerm_resource_group.main.name
  location                   = azurerm_resource_group.main.location
  env                        = var.env
  vnet_id                    = module.vnet.id
  private_endpoint_subnet_id = module.vnet.redis_subnet_id
  tags                       = local.tags
}

module "broker" {
  source                 = "./modules/broker"
  resource_group_name    = azurerm_resource_group.main.name
  location               = azurerm_resource_group.main.location
  env                    = var.env
  container_app_env_id   = module.vnet.container_app_env_id
  key_vault_uri          = module.key_vault.uri
  key_vault_id           = module.key_vault.id
  rbac_propagation_delay = var.rbac_propagation_delay
  tags                   = local.tags

  depends_on = [module.key_vault]
}

module "web_app" {
  source                           = "./modules/web_app"
  resource_group_name              = azurerm_resource_group.main.name
  location                         = azurerm_resource_group.main.location
  env                              = var.env
  container_app_env_id             = module.vnet.container_app_env_id
  container_app_env_default_domain = module.vnet.container_app_env_default_domain
  rbac_propagation_delay           = var.rbac_propagation_delay
  app_image_tag                    = var.app_image_tag
  max_replicas                     = var.web_max_replicas
  allowed_ingress_cidrs            = var.allowed_ingress_cidrs
  key_vault_uri                    = module.key_vault.uri
  key_vault_id                     = module.key_vault.id
  github_repository_owner          = var.github_repository_owner
  ghcr_username                    = var.ghcr_username
  ghcr_token                       = var.ghcr_token
  custom_domain                    = var.custom_domain
  tags                             = local.tags

  depends_on = [module.key_vault]
}

module "api_app" {
  source                           = "./modules/api_app"
  resource_group_name              = azurerm_resource_group.main.name
  location                         = azurerm_resource_group.main.location
  env                              = var.env
  container_app_env_id             = module.vnet.container_app_env_id
  container_app_env_default_domain = module.vnet.container_app_env_default_domain
  extra_cors_origins               = distinct(concat(var.extra_cors_origins, compact([module.web_app.custom_domain_origin])))
  rbac_propagation_delay           = var.rbac_propagation_delay
  app_image_tag                    = var.app_image_tag
  max_replicas                     = var.api_max_replicas
  db_connection_budget             = var.api_db_connection_budget
  key_vault_uri                    = module.key_vault.uri
  key_vault_id                     = module.key_vault.id
  github_repository_owner          = var.github_repository_owner
  ghcr_username                    = var.ghcr_username
  ghcr_token                       = var.ghcr_token
  acs_mail_configured              = var.acs != null
  acs_email_connection_string      = try(module.mail[0].connection_string, "")
  acs_email_sender_address         = try(module.mail[0].sender_address, "")
  captcha_enabled                  = var.captcha_enabled
  messaging_enabled                = var.messaging_enabled
  captcha_secret                   = var.captcha_secret
  push_vapid_public_key            = var.push_vapid_public_key
  push_vapid_private_key           = var.push_vapid_private_key
  push_vapid_subject               = var.push_vapid_subject
  push_fcm_credentials             = var.push_fcm_credentials
  storage_account_id               = module.storage.id
  storage_blob_endpoint            = module.storage.blob_endpoint
  storage_container_name           = module.storage.container_name
  postgres_fqdn                    = module.postgres.fqdn
  postgres_database                = module.postgres.postgres_db_name
  database_roles_ready             = module.db_roles.ready
  redis_id                         = module.redis.id
  redis_hostname                   = module.redis.hostname
  redis_port                       = module.redis.port
  broker_app_name                  = module.broker.app_name
  broker_port                      = module.broker.port
  broker_username                  = module.broker.username
  tags                             = local.tags

  web_app_name = module.web_app.app_name

  ingress_trusted_proxy_count = var.ingress_trusted_proxy_count

  depends_on = [module.key_vault, module.postgres, module.storage, module.redis, module.broker]

  mail_delivery_report_key = var.mail_delivery_report_key

  app_insights_id                = azurerm_application_insights.main.id
  app_insights_connection_string = azurerm_application_insights.main.connection_string

  otlp_export_enabled       = var.monitoring_enabled && var.api_otlp_export_enabled
  otlp_metrics_url          = var.monitoring_enabled ? "https://${module.monitoring_vm[0].private_ip}/api/v1/otlp/v1/metrics" : ""
  otlp_password_secret_name = try(module.monitoring_vm[0].push_password_secret_name, "")
  otlp_ca_secret_name       = try(module.monitoring_vm[0].ca_certificate_secret_name, "")
}

check "api_connection_budget_fits_the_server" {
  assert {
    condition     = var.api_db_connection_budget <= module.postgres.usable_connections
    error_message = "The API fleet may hold ${var.api_db_connection_budget} connections and ${var.postgres_sku_name} leaves ${module.postgres.usable_connections} for ordinary logins once the superuser reserve is taken. Lower api_db_connection_budget or move to a larger SKU."
  }
}

check "every_api_replica_gets_a_connection" {
  assert {
    condition     = floor(var.api_db_connection_budget / var.api_max_replicas) >= 1
    error_message = "api_db_connection_budget (${var.api_db_connection_budget}) divided by api_max_replicas (${var.api_max_replicas}) is less than one connection per replica, so the pool size would be floored at 1 and the budget would no longer mean what it says."
  }
}

check "api_upstream_matches_api_app" {
  assert {
    condition     = strcontains(module.web_app.api_upstream, "//${module.api_app.app_name}.internal.")
    error_message = "The edge proxies to ${module.web_app.api_upstream}, which does not name the API app (${module.api_app.app_name}). One of the two name patterns has moved without the other."
  }
}

module "monitoring_vm" {
  source              = "./modules/monitoring_vm"
  count               = var.monitoring_enabled ? 1 : 0
  resource_group_name = azurerm_resource_group.main.name
  resource_group_id   = azurerm_resource_group.main.id
  location            = azurerm_resource_group.main.location
  env                 = var.env
  subnet_id           = module.vnet.monitoring_subnet_id
  subnet_cidr         = module.vnet.monitoring_subnet_cidr
  size                = var.monitoring_vm_size
  key_vault_id        = module.key_vault.id
  operator_object_ids = var.monitoring_operator_object_ids
  alerts_enabled      = var.alert_email != ""
  action_group_id     = module.diagnostics.action_group_id
  tags                = local.tags

  depends_on = [module.key_vault]
}

module "grafana_app" {
  source                           = "./modules/grafana_app"
  count                            = var.monitoring_enabled ? 1 : 0
  resource_group_name              = azurerm_resource_group.main.name
  resource_group_id                = azurerm_resource_group.main.id
  location                         = azurerm_resource_group.main.location
  env                              = var.env
  tenant_id                        = data.azurerm_client_config.current.tenant_id
  subscription_id                  = data.azurerm_client_config.current.subscription_id
  container_app_env_id             = module.vnet.container_app_env_id
  container_app_env_default_domain = module.vnet.container_app_env_default_domain
  custom_domain                    = var.grafana_custom_domain
  image                            = "ghcr.io/${var.github_repository_owner}/kanbanproject-grafana:${coalesce(var.grafana_image_tag, var.app_image_tag)}"
  prometheus_url                   = "https://${module.monitoring_vm[0].private_ip}"
  read_password_secret_name        = module.monitoring_vm[0].read_password_secret_name
  ca_certificate_secret_name       = module.monitoring_vm[0].ca_certificate_secret_name
  key_vault_id                     = module.key_vault.id
  key_vault_uri                    = module.key_vault.uri
  log_analytics_workspace_id       = azurerm_log_analytics_workspace.main.id
  ghcr_username                    = var.ghcr_username
  ghcr_token                       = var.ghcr_token
  rbac_propagation_delay           = var.rbac_propagation_delay
  tags                             = local.tags
}

module "diagnostics" {
  source = "./modules/diagnostics"

  env                        = var.env
  location                   = azurerm_resource_group.main.location
  log_analytics_workspace_id = azurerm_log_analytics_workspace.main.id
  container_app_id           = module.api_app.container_app_id
  container_cpu_cores        = module.api_app.cpu_cores
  container_memory_bytes     = module.api_app.memory_bytes
  container_app_env_id       = module.vnet.container_app_env_id
  resource_group_name        = azurerm_resource_group.main.name
  alert_email                = var.alert_email
  tags                       = local.tags

  key_vault_id                 = module.key_vault.id
  postgres_server_id           = module.postgres.postgres_server_id
  acs_configured               = var.acs != null
  acs_communication_service_id = try(module.mail[0].id, "")
  acs_resource_group_name      = try(var.acs.resource_group_name, "")

  container_app_url        = module.web_app.container_app_url
  mail_delivery_report_key = var.mail_delivery_report_key

  web_container_app_id    = module.web_app.container_app_id
  broker_container_app_id = module.broker.container_app_id
  app_insights_id         = azurerm_application_insights.main.id

  storage_account_id = module.storage.id
  redis_cluster_id   = module.redis.id
  postgres_burstable = startswith(var.postgres_sku_name, "B_")
}
