# Deploy su Oracle Cloud Always Free

Obiettivo: VM Always Free (meglio **Ampere A1 ARM**) con il bot Spring Boot sempre acceso.

## 1. Account Oracle

1. Apri https://www.oracle.com/cloud/free/
2. Crea account (serve carta, in genere **non addebitano** se resti nel free).
3. Scegli una home region europea se disponibile (es. Frankfurt / Amsterdam).

## 2. Crea la VM (Compute → Instances → Create)

| Campo | Valore consigliato |
|------|---------------------|
| Image | Oracle Linux 8/9 **o** Ubuntu 22.04 |
| Shape | **VM.Standard.A1.Flex** (Ampere, Always Free) |
| OCPU | 1 (o 2 se disponibili) |
| Memory | 6 GB (o 12 se disponibili) |
| Networking | VCN di default + IP pubblico |
| SSH keys | genera/scarica la chiave e **conservala** |

Se compare **Out of capacity / Out of host capacity**: cambia region o riprova più tardi. È il “se trovi capacità”.

## 3. Apri la porta 8080

In **Virtual Cloud Network** → subnet della VM → **Security List** (o NSG):

- Ingress: TCP **8080**, Source `0.0.0.0/0` (Demo) oppure solo il tuo IP.

## 4. Copia il codice sulla VM

Dal tuo PC (PowerShell), con IP pubblico e chiave SSH:

```powershell
scp -i Percorso\chiave.key -r C:\Users\11624528\trading-agent opc@PUBLIC_IP:~/
```

Su Ubuntu l’utente è spesso `ubuntu` invece di `opc`.

## 5. Setup e avvio

```bash
ssh -i Percorso/chiave.key opc@PUBLIC_IP
cd ~/trading-agent
chmod +x infra/oracle/setup-vm.sh
./infra/oracle/setup-vm.sh
nano ~/trading-agent/backend/.env   # chiavi Demo
sudo systemctl start trading-agent
sudo systemctl status trading-agent
```

Apri: `http://PUBLIC_IP:8080/`

## 6. Alternative con Docker (opzionale)

Sulla VM, se preferisci container:

```bash
cd ~/trading-agent/backend
docker build -t trading-agent .
docker run -d --name trading-agent --restart unless-stopped -p 8080:8080 \
  --env-file .env \
  -e SERVER_ADDRESS=0.0.0.0 \
  trading-agent
```

Su Ampere usa build nativa ARM (niente `--platform linux/amd64` se non serve).

## Note

- Spegnendo la VM Oracle il bot si ferma (come sul PC).
- Non committare `.env` con le chiavi.
- Il free Ampere ha un tetto totale account (es. 4 OCPU / 24 GB ripartibili): resta nei limiti Always Free.
