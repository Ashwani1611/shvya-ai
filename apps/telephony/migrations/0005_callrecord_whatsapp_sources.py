from django.db import migrations, models


class Migration(migrations.Migration):
    dependencies = [("telephony", "0004_calldevicediagnostic")]

    operations = [
        migrations.AlterField(
            model_name="callrecord",
            name="source",
            field=models.CharField(
                choices=[
                    ("android_sim", "Android SIM"),
                    ("cloud", "Cloud telephony"),
                    ("manual", "Manual"),
                    ("whatsapp", "WhatsApp"),
                    ("whatsapp_business", "WhatsApp Business"),
                ],
                default="android_sim",
                max_length=24,
            ),
        ),
    ]
