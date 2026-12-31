//! OpenMLS devices driven over stdin: `<device> <command> [hex arguments]`, one reply line each.

use std::{
    collections::HashMap,
    error::Error,
    io::{self, BufRead, Write},
};

use openmls::prelude::{tls_codec::*, *};
use openmls_basic_credential::SignatureKeyPair;
use openmls_libcrux_crypto::Provider;
use openmls_traits::OpenMlsProvider;

type Reply = Result<String, Box<dyn Error>>;

const GROUP_NAME_EXTENSION: u16 = 0xf0a1;

struct Device {
    provider: Provider,
    signer: SignatureKeyPair,
    credential: CredentialWithKey,
    group: Option<MlsGroup>,
}

impl Device {
    fn new(suite: Ciphersuite, name: &str) -> Result<Self, Box<dyn Error>> {
        let provider = Provider::new().map_err(|e| format!("{e:?}"))?;
        let signer = SignatureKeyPair::new(suite.signature_algorithm()).map_err(|e| format!("{e:?}"))?;
        signer.store(provider.storage()).map_err(|e| format!("{e:?}"))?;
        let credential = CredentialWithKey {
            credential: BasicCredential::new(name.as_bytes().to_vec()).into(),
            signature_key: signer.public().into(),
        };
        Ok(Self { provider, signer, credential, group: None })
    }

    fn run(&mut self, suite: Ciphersuite, command: &str, args: &[&str]) -> Reply {
        match command {
            "key-package" => {
                let bundle = KeyPackage::builder()
                    .leaf_node_capabilities(capabilities(suite))
                    .build(suite, &self.provider, &self.signer, self.credential.clone())?;
                return encode(MlsMessageOut::from(bundle.key_package().clone()));
            }
            "create" => {
                self.group = Some(self.create(suite, &hex::decode(args[0])?, hex::decode(args[1])?)?);
                return Ok("created".into());
            }
            "join" => {
                let MlsMessageBodyIn::Welcome(welcome) = decode(args[0])?.extract() else {
                    return Err("not a Welcome".into());
                };
                let config = MlsGroupJoinConfig::builder()
                    .use_ratchet_tree_extension(true)
                    .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
                    .build();
                let staged = StagedWelcome::new_from_welcome(&self.provider, &config, welcome, None)?;
                self.group = Some(staged.into_group(&self.provider)?);
                return Ok("joined".into());
            }
            _ => {}
        }

        let (provider, signer) = (&self.provider, &self.signer);
        let group = self.group.as_mut().ok_or("not in a group")?;
        match command {
            "epoch" => Ok(format!(
                "{}:{}",
                group.epoch().as_u64(),
                hex::encode(group.epoch_authenticator().as_slice())
            )),
            "add" => {
                let mut packages = vec![];
                for arg in args {
                    let MlsMessageBodyIn::KeyPackage(package) = decode(arg)?.extract() else {
                        return Err("not a key package".into());
                    };
                    packages.push(package.validate(provider.crypto(), ProtocolVersion::Mls10)?);
                }
                let (commit, welcome, _) = group.add_members(provider, signer, &packages)?;
                group.merge_pending_commit(provider)?;
                Ok(format!("{} {}", encode(commit)?, encode(welcome)?))
            }
            "update" => {
                let commit = group.self_update(provider, signer, LeafNodeParameters::default())?.into_commit();
                group.merge_pending_commit(provider)?;
                encode(commit)
            }
            "remove" => {
                let leaf = group
                    .members()
                    .find(|member| member.credential.serialized_content() == args[0].as_bytes())
                    .ok_or("no such member")?
                    .index;
                let (commit, _, _) = group.remove_members(provider, signer, &[leaf])?;
                group.merge_pending_commit(provider)?;
                encode(commit)
            }
            "send" => encode(group.create_message(provider, signer, &hex::decode(args[0])?)?),
            "receive" => {
                let message = decode(args[0])?.try_into_protocol_message()?;
                match group.process_message(provider, message)?.into_content() {
                    ProcessedMessageContent::ApplicationMessage(text) => {
                        Ok(format!("text {}", hex::encode(text.into_bytes())))
                    }
                    ProcessedMessageContent::StagedCommitMessage(commit) => {
                        group.merge_staged_commit(provider, *commit)?;
                        Ok("commit".into())
                    }
                    _ => Err("unexpected content".into()),
                }
            }
            _ => Err("unknown command".into()),
        }
    }

    fn create(&self, suite: Ciphersuite, id: &[u8], name: Vec<u8>) -> Result<MlsGroup, Box<dyn Error>> {
        let name_type = ExtensionType::Unknown(GROUP_NAME_EXTENSION);
        let extensions = Extensions::from_vec(vec![
            Extension::RequiredCapabilities(RequiredCapabilitiesExtension::new(&[name_type], &[], &[])),
            Extension::Unknown(GROUP_NAME_EXTENSION, UnknownExtension(name)),
        ])?;
        let config = MlsGroupCreateConfig::builder()
            .ciphersuite(suite)
            .capabilities(capabilities(suite))
            .use_ratchet_tree_extension(true)
            .wire_format_policy(PURE_CIPHERTEXT_WIRE_FORMAT_POLICY)
            .with_group_context_extensions(extensions)
            .build();
        Ok(MlsGroup::new_with_group_id(
            &self.provider,
            &self.signer,
            &config,
            GroupId::from_slice(id),
            self.credential.clone(),
        )?)
    }
}

fn capabilities(suite: Ciphersuite) -> Capabilities {
    let name_type = ExtensionType::Unknown(GROUP_NAME_EXTENSION);
    Capabilities::new(None, Some(&[suite]), Some(&[name_type]), None, Some(&[CredentialType::Basic]))
}

fn decode(message: &str) -> Result<MlsMessageIn, Box<dyn Error>> {
    Ok(MlsMessageIn::tls_deserialize_exact(hex::decode(message)?)?)
}

fn encode(message: MlsMessageOut) -> Reply {
    Ok(hex::encode(message.tls_serialize_detached()?))
}

fn main() -> Result<(), Box<dyn Error>> {
    let suite = Ciphersuite::try_from(std::env::args().nth(1).ok_or("no suite given")?.parse::<u16>()?)?;
    let mut devices: HashMap<String, Device> = HashMap::new();
    for line in io::stdin().lock().lines() {
        let line = line?;
        let fields: Vec<&str> = line.split(' ').collect();
        if !devices.contains_key(fields[0]) {
            devices.insert(fields[0].into(), Device::new(suite, fields[0])?);
        }
        let device = devices.get_mut(fields[0]).ok_or("no device")?;
        match device.run(suite, fields[1], &fields[2..]) {
            Ok(reply) => println!("ok {reply}"),
            Err(error) => println!("error {}", format!("{error:?}").replace('\n', " ")),
        }
        io::stdout().flush()?;
    }
    Ok(())
}
